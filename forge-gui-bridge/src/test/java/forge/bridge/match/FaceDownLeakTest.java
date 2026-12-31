package forge.bridge.match;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import forge.ai.ComputerUtil;
import forge.bridge.Main;
import forge.bridge.TableTestEnv;
import forge.bridge.proj.Outbox;
import forge.game.Game;
import forge.game.GameLogEntry;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.ability.AbilityFactory;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.model.FModel;
import forge.player.GamePlayerUtil;

/**
 * A card the other player exiles or casts face down is never named in anything sent to me, not even for the one beat of
 * the move: the engine has to turn it over before it fires the zone events.
 */
public class FaceDownLeakTest {
    private Main.Running sidecar;
    private Game game;
    private Player me;
    private Player opp;
    private final List<String> toMe = new ArrayList<>();
    private final List<String> toOpp = new ArrayList<>();

    @BeforeMethod
    public void setUp() throws Exception {
        sidecar = TableTestEnv.start();
        final RegisteredPlayer human = new RegisteredPlayer(sidecar.app.loadDeck("mono-red-madness"));
        human.setPlayer(GamePlayerUtil.getGuiPlayer());
        final RegisteredPlayer ai = new RegisteredPlayer(sidecar.app.loadDeck("mono-blue-faeries"));
        ai.setPlayer(GamePlayerUtil.createAiPlayer("Opp", "Default"));
        game = new Match(new GameRules(GameType.Constructed), List.of(human, ai), "face-down-test").createGame();
        me = game.getPlayers().get(0);
        opp = game.getPlayers().get(1);
        toMe.clear();
        toOpp.clear();
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        sidecar.stop();
    }

    @Test
    public void aForetoldCardIsNeverNamed() {
        final Card card = put(opp, "Saw It Coming", ZoneType.Hand);
        watch();
        final SpellAbility foretell = card.getSpellAbilities().stream().filter(SpellAbility::isForetelling).findFirst().orElseThrow();
        foretell.setActivatingPlayer(opp);
        foretell.resolve();
        assertHidden(card);
        assertOwnerNeverLosesSight(card);
    }

    /** One row per engine path that exiles face down: ability, whose card, from where, whether its owner may look. */
    @DataProvider
    public Object[][] faceDownExiles() {
        return new Object[][] {
            { "DB$ ChangeZone | Defined$ Self | Origin$ Hand | Destination$ Exile | ExileFaceDown$ True", ZoneType.Hand },
            { "DB$ ChangeZone | Origin$ Hand | Destination$ Exile | ChangeType$ Card | ChangeNum$ 1 | Mandatory$ True"
                    + " | ExileFaceDown$ True", ZoneType.Hand },
            { "DB$ ChangeZoneAll | Origin$ Hand | Destination$ Exile | ChangeType$ Card | ExileFaceDown$ True", ZoneType.Hand },
            { "DB$ Dig | Defined$ You | DigNum$ 1 | ChangeNum$ All | DestinationZone$ Exile | ExileFaceDown$ True", ZoneType.Library },
            { "DB$ DigMultiple | Defined$ You | DigNum$ 1 | ChangeValid$ Creature | DestinationZone$ Exile | ExileFaceDown$ True",
                    ZoneType.Library },
        };
    }

    @Test(dataProvider = "faceDownExiles")
    public void aCardExiledFaceDownIsNeverNamed(final String script, final ZoneType from) {
        final Card card = put(opp, "Grizzly Bears", from);
        watch();
        resolve(script, card);
        assertHidden(card);
    }

    @Test
    public void aHeistedCardIsNeverNamedToItsOwner() {
        final Card card = put(me, "Grizzly Bears", ZoneType.Library);
        final Card source = put(opp, "Island", ZoneType.Battlefield);
        watch();
        final SpellAbility heist = AbilityFactory.getAbility("DB$ Heist | ValidTgts$ Opponent", source);
        heist.setActivatingPlayer(opp);
        heist.getTargets().add(me);
        heist.resolve();
        assertHidden(card);
    }

    @Test
    public void aDisguisedSpellIsNeverNamed() {
        final Card card = put(opp, "Nervous Gardener", ZoneType.Hand);
        for (int i = 0; i < 3; i++) {
            put(opp, "Mountain", ZoneType.Battlefield);
        }
        watch();
        final SpellAbility cast = card.getSpellAbilities().stream().filter(SpellAbility::isCastFaceDown).findFirst().orElseThrow();
        cast.setActivatingPlayer(opp);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(opp, cast, null), "the face-down cast failed");
        assertFalse(game.getStack().isEmpty(), "nothing on the stack");
        assertNotNamed(card);
        game.getStack().resolveStack();
        assertNotNamed(card);
    }

    private static Card put(final Player p, final String name, final ZoneType zone) {
        final Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard(name), p);
        p.getZone(zone).add(c);
        return c;
    }

    private void resolve(final String script, final Card host) {
        final SpellAbility sa = AbilityFactory.getAbility(script, host);
        sa.setActivatingPlayer(opp);
        sa.resolve();
    }

    /** Both seats' streams and history panels, as a table session wires them. */
    private void watch() {
        watch(me, toMe);
        watch(opp, toOpp);
    }

    private void watch(final Player viewer, final List<String> sink) {
        final Outbox outbox = new Outbox();
        outbox.setSink(sink::add);
        outbox.bind(game.getView(), viewer.getView(), null);
        game.subscribeToEvents(new EventTap(outbox, new Pacer()));
        new GameHistory(outbox, game).watch();
    }

    private void assertHidden(final Card card) {
        final Card now = game.getCardState(card);
        assertTrue(now.isInZone(ZoneType.Exile) && now.isFaceDown(), "not exiled face down: " + now.getZone());
        assertNotNamed(card);
    }

    /** Whoever may not identify the card (me) got neither its name nor its card id, in any message. */
    private void assertNotNamed(final Card card) {
        final String name = card.getPaperCard().getName();
        assertTrue(toMe.size() > 1, "nothing was sent: " + toMe);
        for (final String message : toMe) {
            assertFalse(message.contains(name), "names " + name + ": " + message);
            assertFalse(message.contains("\"c" + card.getId() + "\""), "identifies " + name + ": " + message);
        }
        for (final GameLogEntry e : game.getGameLog().getAllEntries()) {
            assertFalse(e.message().contains(name), "the history names " + name + ": " + e.message());
        }
    }

    /** The player who foretold it keeps seeing it: no message lists it in exile as an unknown card. */
    private void assertOwnerNeverLosesSight(final Card card) {
        int listed = 0;
        for (final String message : toOpp) {
            final JsonObject patch = JsonParser.parseString(message).getAsJsonObject().getAsJsonObject("patch");
            final JsonObject players = patch == null ? null : patch.getAsJsonObject("players");
            final JsonObject player = players == null ? null : players.getAsJsonObject("p" + opp.getView().getId());
            final JsonElement exile = player == null ? null : player.getAsJsonObject("zones").get("exile");
            if (exile != null) {
                assertEquals(exile.getAsJsonArray().get(0).getAsString(), "c" + card.getId(), message);
                listed++;
            }
        }
        assertTrue(listed > 0, "never listed in exile: " + toOpp);
    }
}
