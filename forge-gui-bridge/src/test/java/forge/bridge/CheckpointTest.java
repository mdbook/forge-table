package forge.bridge;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.testng.annotations.Test;

import com.google.gson.JsonObject;

import forge.game.Game;
import forge.game.zone.ZoneType;

/**
 * Save and resume ({@link Checkpointer}): a game saves its board at priority; a new sidecar started with
 * {@code --resume} deals that board, and its own first checkpoint is the same board again (a fixed point, so a
 * game survives any number of restarts). The checkpoint goes when the game ends.
 */
public class CheckpointTest {

    @Test
    public void aResumedGameIsTheGameThatWasSaved() throws Exception {
        final Path dirA = Files.createTempDirectory("checkpoint-a");
        final Path dirB = Files.createTempDirectory("checkpoint-b");
        final Path a = dirA.resolve("checkpoint.json");
        final Path b = dirB.resolve("checkpoint.json");

        final BridgeApp.Options oa = TableTestEnv.options();
        oa.checkpoint = a.toString();
        final String saved;
        try (AutoPassTest.Game g = new AutoPassTest.Game(Main.boot(oa), AutoPassTest.Game.defaultParams("resume-board.txt"), false)) {
            g.awaitPriority();
            g.sidecar().app.flushCheckpoint();
            final JsonObject c = Checkpointer.read(a);
            saved = c.get("state").getAsString();
            assertEquals(c.get("deck").getAsString(), "mono-red-madness");
            assertEquals(c.get("ai").getAsString(), "Default");
            for (final String kept : new String[] {"turn=5", "activephase=MAIN1", "p0life=13", "p1life=17", "Mountain|Tapped",
                    "Counters:P1P1=2", "AttachedTo:", "FaceDown", "SummonSick", "p0graveyard=Fireblast", "p0exile=Counterspell",
                    "p1library=Island;Island;Island;Island;Island;Island;Island;Island;Island;Accumulated Knowledge"}) {
                assertTrue(printings(saved).contains(kept), kept + " not in the checkpoint:\n" + saved);
            }
            // a restart: the next sidecar gets this game's files
            Files.copy(a, b);
            Files.copy(Checkpointer.deckFile(a, 0), Checkpointer.deckFile(b, 0));
            Files.copy(Checkpointer.deckFile(a, 1), Checkpointer.deckFile(b, 1));
        }
        awaitGone(a);
        assertFalse(Files.exists(a), "the game ended: its checkpoint stays behind");

        final BridgeApp.Options ob = TableTestEnv.options();
        ob.checkpoint = b.toString();
        ob.resume = true;
        ob.deck = null; // nothing from the command line: all of it comes from the checkpoint
        ob.oppDeck = null;
        try (AutoPassTest.Game g = new AutoPassTest.Game(Main.boot(ob), null, false)) {
            g.awaitPriority();
            g.sidecar().app.flushCheckpoint();
            final JsonObject c = Checkpointer.read(b);
            assertEquals(ids(c.get("state").getAsString()), ids(saved));
            assertEquals(c.get("oppDeck").getAsString(), "mono-blue-faeries");
        }
    }

    /** A new sidecar playing on from a save of the resume-board.txt game (turn 5, 13 to 17 life). */
    private static Main.Running resumed() throws Exception {
        final Path a = Files.createTempDirectory("checkpoint-a").resolve("checkpoint.json");
        final Path b = Files.createTempDirectory("checkpoint-b").resolve("checkpoint.json");
        final BridgeApp.Options oa = TableTestEnv.options();
        oa.checkpoint = a.toString();
        try (AutoPassTest.Game g = new AutoPassTest.Game(Main.boot(oa), AutoPassTest.Game.defaultParams("resume-board.txt"), false)) {
            g.awaitPriority();
            g.sidecar().app.flushCheckpoint();
            Files.copy(a, b);
            Files.copy(Checkpointer.deckFile(a, 0), Checkpointer.deckFile(b, 0));
            Files.copy(Checkpointer.deckFile(a, 1), Checkpointer.deckFile(b, 1));
        }
        final BridgeApp.Options ob = TableTestEnv.options();
        ob.checkpoint = b.toString();
        ob.resume = true;
        ob.deck = null;
        ob.oppDeck = null;
        return Main.boot(ob);
    }

    /** The save replaces the opening hands: no play-or-draw and no "keep your hand?" over an empty table first. */
    @Test
    public void aResumedGameAsksNothingBeforeItsBoardIsBack() throws Exception {
        try (AutoPassTest.Game g = new AutoPassTest.Game(resumed(), null, false)) {
            g.autoKeep = false;
            JsonObject first = g.snapshot.has("prompt") ? g.snapshot.getAsJsonObject("prompt") : null;
            if (first == null || "waiting".equals(first.get("kind").getAsString())) {
                first = g.await(m -> "prompt".equals(m.get("t").getAsString()) && !"waiting".equals(m.get("kind").getAsString()));
            }
            assertEquals(first.get("kind").getAsString(), "priority", "asked before the board was back: " + first);
            assertEquals(game(g).getPhaseHandler().getTurn(), 5);
        }
    }

    /** Rematch reuses the resumed match: it must be a new game all the same, with an opening hand and 20 life. */
    @Test
    public void aRematchAfterAResumeIsANewGame() throws Exception {
        try (AutoPassTest.Game g = new AutoPassTest.Game(resumed(), null, false)) {
            g.awaitPriority();
            final Game old = game(g);
            assertEquals(old.getRegisteredPlayers().get(0).getLife(), 13, "the saved board");
            final JsonObject concede = new JsonObject();
            concede.addProperty("t", "act");
            concede.addProperty("kind", "concede");
            g.send(concede);
            g.await(m -> "gameOver".equals(m.get("t").getAsString()));
            final JsonObject rematch = new JsonObject();
            rematch.addProperty("t", "act");
            rematch.addProperty("kind", "nextGame");
            rematch.addProperty("decision", "NEW");
            g.send(rematch);
            final int[] hand = {-1};
            g.await(m -> {
                if (!"prompt".equals(m.get("t").getAsString())) {
                    return false;
                }
                final String kind = m.get("kind").getAsString();
                if ("mulligan".equals(kind)) {
                    hand[0] = game(g).getRegisteredPlayers().get(0).getCardsIn(ZoneType.Hand).size();
                }
                if ("mulligan".equals(kind) || "confirm".equals(kind)) {
                    final JsonObject ok = new JsonObject();
                    ok.addProperty("t", "act");
                    ok.addProperty("kind", "ok");
                    ok.addProperty("pid", m.get("pid").getAsLong());
                    g.send(ok);
                }
                return "priority".equals(kind);
            });
            assertTrue(game(g) != old, "no new game");
            assertEquals(hand[0], 7, "the opening hand to keep");
            assertEquals(game(g).getRegisteredPlayers().get(0).getLife(), 20);
            assertTrue(game(g).getPhaseHandler().getTurn() <= 2, "the old board again: turn " + game(g).getPhaseHandler().getTurn());
            // End it cleanly: Forge is process-global, the next test boots into it.
            g.send(concede);
            g.await(m -> "gameOver".equals(m.get("t").getAsString()));
        }
    }

    private static Game game(final AutoPassTest.Game g) {
        return g.sidecar().app.match().getGame();
    }

    /**
     * The beginning of combat is a step Checkpointer saves at, and a game resumed there has no Combat yet (it is made
     * as the step begins, and the resume skips that): the step after it must still find one, not throw.
     */
    @Test
    public void aGameResumedAtTheStartOfCombatGoesOn() throws Exception {
        try (AutoPassTest.Game g = new AutoPassTest.Game("resume-combat-begin.txt", false)) {
            // No stop of mine at the beginning of combat or the empty steps after it: the first one is the second main phase.
            g.awaitPriority();
            assertEquals(g.phase(), "MAIN2");
        }
    }

    /** A checkpoint that can't be resumed is moved aside (so the game isn't paused with it again) and the start screen shows. */
    @Test
    public void anUnreadableCheckpointIsMovedAside() throws Exception {
        final Path cp = Files.createTempDirectory("checkpoint-bad").resolve("checkpoint.json");
        Files.writeString(cp, "{\"v\":1,\"sta", java.nio.charset.StandardCharsets.UTF_8);
        final BridgeApp.Options o = TableTestEnv.options();
        o.checkpoint = cp.toString();
        o.resume = true;
        final Main.Running r = Main.boot(o);
        try {
            assertFalse(Files.exists(cp));
            assertTrue(Files.isRegularFile(cp.resolveSibling("checkpoint.json.bad")));
            assertEquals(r.app.match(), null, "nothing dealt: the start screen");
        } finally {
            r.stop();
        }
    }

    /** Conceding queued the removal on the checkpoint thread. */
    private static void awaitGone(final Path a) throws InterruptedException {
        for (int i = 0; i < 50 && Files.exists(a); i++) {
            Thread.sleep(100);
        }
    }

    /** Without the printing of each card ({@code |Set:TRK|Art:1}). */
    private static String printings(final String state) {
        return state.replaceAll("\\|Set:[^|;]*|\\|Art:\\d+", "");
    }

    /** Card ids are the dealing game's own: compare boards without them. */
    private static String ids(final String state) {
        return state.replaceAll("(Id|AttachedTo|ExiledWith):\\d+", "$1:#");
    }
}
