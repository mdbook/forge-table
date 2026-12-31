package forge.bridge.proj;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

import forge.bridge.Main;
import forge.bridge.TableTestEnv;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.model.FModel;
import forge.player.GamePlayerUtil;

/** Which card leaves a hand unseen is its owner's secret, also when the other player knew the hand's cards. */
public class SecretHandPickTest {
    private Main.Running sidecar;
    private Game game;
    private Player me;
    private Player opp;
    private ViewProjector projector;

    @BeforeMethod
    public void setUp() throws Exception {
        sidecar = TableTestEnv.start();
        final RegisteredPlayer human = new RegisteredPlayer(sidecar.app.loadDeck("mono-red-madness"));
        human.setPlayer(GamePlayerUtil.getGuiPlayer());
        final RegisteredPlayer ai = new RegisteredPlayer(sidecar.app.loadDeck("mono-blue-faeries"));
        ai.setPlayer(GamePlayerUtil.createAiPlayer("Opp", "Default"));
        game = new Match(new GameRules(GameType.Constructed), List.of(human, ai), "secret-pick-test").createGame();
        me = game.getPlayers().get(0);
        opp = game.getPlayers().get(1);
        projector = new ViewProjector(me.getView());
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        sidecar.stop();
    }

    @Test
    public void aCardPutBackUnseenHidesTheRevealedHand() {
        final List<Card> hand = hand(opp);
        reveal(hand.subList(0, 2));
        final String unknown = ids(opp, "hand").get(2);
        assertEquals(known(ids(opp, "hand")), 2, "revealed: " + ids(opp, "hand"));

        final CardView back = CardView.get(hand.get(0));
        move(opp, hand.get(0), ZoneType.Hand, ZoneType.Library);
        projector.onToLibrary(back, ZoneType.Hand, opp.getView());
        projector.diff(game.getView());
        assertEquals(known(ids(opp, "hand")), 0, "the cards that stayed name the one that left: " + ids(opp, "hand"));
        assertFalse(ids(opp, "hand").contains(unknown), "the unknown card's old slot shows it stayed");
        final String from = projector.takePriorId(back);
        assertTrue(from != null && from.startsWith("x"), "the move names the card put back: " + from);

        projector.onResolved();
        projector.diff(game.getView());
        assertEquals(known(ids(opp, "library")), 0, "the card put back is named on the library: " + ids(opp, "library"));

        // The cards that stayed changed ids without moving: a later move must not name the ones they had.
        move(opp, hand.get(1), ZoneType.Hand, ZoneType.Library);
        projector.onToLibrary(CardView.get(hand.get(1)), ZoneType.Hand, opp.getView());
        projector.diff(game.getView());
        final String next = projector.takePriorId(CardView.get(hand.get(1)));
        assertTrue(next != null && next.startsWith("x"), "the next move names its card: " + next);
    }

    @Test
    public void aCardExiledFaceDownHidesTheRevealedHand() {
        final List<Card> hand = hand(opp);
        reveal(hand);
        // As the engine foretells: the card moves first and turns face down in exile.
        move(opp, hand.get(0), ZoneType.Hand, ZoneType.Exile);
        projector.diff(game.getView());
        hand.get(0).turnFaceDown(true);
        projector.diff(game.getView());
        assertEquals(known(ids(opp, "exile")), 0, "exiled face down: " + ids(opp, "exile"));
        assertEquals(known(ids(opp, "hand")), 0, "the cards that stayed name the exiled one: " + ids(opp, "hand"));
    }

    @Test
    public void aCardThatLeavesInTheOpenKeepsTheRestKnown() {
        final List<Card> hand = hand(opp);
        reveal(hand);
        move(opp, hand.get(0), ZoneType.Hand, ZoneType.Graveyard);
        projector.diff(game.getView());
        assertEquals(known(ids(opp, "hand")), 2, "after a discard: " + ids(opp, "hand"));
        move(opp, hand.get(1), ZoneType.Hand, ZoneType.Exile);
        projector.diff(game.getView());
        projector.onResolved();
        projector.diff(game.getView());
        assertEquals(known(ids(opp, "hand")), 1, "after an exile face up: " + ids(opp, "hand"));
    }

    @Test
    public void aCardRevealedAndPutOnTopStaysKnown() {
        final List<Card> hand = hand(opp);
        reveal(hand);
        // Revealed again by what is resolving now, as "reveal a card from your hand and put it on top" does.
        projector.onRevealed(List.of(CardView.get(hand.get(0))));
        move(opp, hand.get(0), ZoneType.Hand, ZoneType.Library);
        projector.onToLibrary(CardView.get(hand.get(0)), ZoneType.Hand, opp.getView());
        projector.diff(game.getView());
        projector.onResolved();
        projector.diff(game.getView());
        assertEquals(known(ids(opp, "library")), 1, "revealed and put on top: " + ids(opp, "library"));
        assertEquals(known(ids(opp, "hand")), 2, "the others are still known: " + ids(opp, "hand"));
    }

    @Test
    public void myOwnSecretPickClearsTheRevealedMarks() {
        final List<Card> hand = hand(me);
        projector.diff(game.getView());
        projector.onRevealedToOpponent(views(hand));
        projector.onResolved();
        projector.diff(game.getView());
        assertEquals(marked(), 3);
        move(me, hand.get(0), ZoneType.Hand, ZoneType.Library);
        projector.onToLibrary(CardView.get(hand.get(0)), ZoneType.Hand, me.getView());
        projector.diff(game.getView());
        assertEquals(marked(), 0, "the opponent no longer knows which of my cards stayed");
        assertEquals(projector.takePriorId(CardView.get(hand.get(0))), "c" + hand.get(0).getId(), "I still see my own card go");
        projector.onResolved();
        projector.diff(game.getView());
        assertEquals(known(ids(me, "library")), 1, "I know what I put on top: " + ids(me, "library"));
    }

    /** Three cards in {@code p}'s hand. */
    private List<Card> hand(final Player p) {
        final List<Card> cards = new ArrayList<>();
        for (final String name : List.of("Grizzly Bears", "Counterspell", "Island")) {
            final Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard(name), p);
            p.getZone(ZoneType.Hand).add(c);
            cards.add(c);
        }
        return cards;
    }

    /** The opponent's {@code cards} were revealed to me by something that has resolved. */
    private void reveal(final List<Card> cards) {
        projector.diff(game.getView());
        projector.onRevealed(views(cards));
        projector.onResolved();
        projector.diff(game.getView());
    }

    private static void move(final Player p, final Card c, final ZoneType from, final ZoneType to) {
        p.getZone(from).remove(c);
        p.getZone(to).add(c, 0);
    }

    private static List<CardView> views(final List<Card> cards) {
        return cards.stream().map(CardView::get).toList();
    }

    private List<String> ids(final Player p, final String zone) {
        final JsonArray ids = projector.snapshot().getAsJsonObject("players").getAsJsonObject("p" + p.getView().getId())
                .getAsJsonObject("zones").getAsJsonArray(zone);
        final List<String> out = new ArrayList<>();
        if (ids != null) {
            ids.forEach(id -> out.add(id.getAsString()));
        }
        return out;
    }

    private static long known(final List<String> ids) {
        return ids.stream().filter(id -> id.startsWith("c")).count();
    }

    private int marked() {
        int n = 0;
        for (final Map.Entry<String, JsonElement> e : projector.snapshot().getAsJsonObject("cards").entrySet()) {
            n += e.getValue().getAsJsonObject().has("revealedToOpponent") ? 1 : 0;
        }
        return n;
    }
}
