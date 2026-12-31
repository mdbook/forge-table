package forge.bridge;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.testng.annotations.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Cards of the opponent's hand revealed to me stay face up there while they stay in the hand, until the opponent puts
 * a card of it somewhere unseen.
 */
public class RevealedHandTest {

    @Test
    public void aRevealedHandStaysVisible() throws Exception {
        try (AutoPassTest.Game g = new AutoPassTest.Game("reveal-hand.txt", false)) {
            try {
                final JsonObject p = g.awaitPriority();
                final String opp = "p0".equals(g.viewer) ? "p1" : "p0";
                final String duress = g.cards.entrySet().stream()
                        .filter(e -> e.getValue().has("state") && "Duress".equals(e.getValue().getAsJsonObject("state").get("name").getAsString()))
                        .map(Map.Entry::getKey).findFirst().orElseThrow();
                g.send(act(p, "card", "card", duress));
                // Answer whatever it asks (target, payment, the reveal, the pick) until it has resolved.
                g.await(m -> {
                    final String t = m.get("t").getAsString();
                    System.out.println("[RevealedHandTest] " + m.toString().substring(0, Math.min(300, m.toString().length())));
                    if ("ask".equals(t)) {
                        final JsonObject r = new JsonObject();
                        r.addProperty("t", "reply");
                        r.addProperty("id", m.get("id").getAsString());
                        final JsonArray v = new JsonArray();
                        if (m.has("items") && m.getAsJsonArray("items").size() > 0) {
                            v.add(m.getAsJsonArray("items").get(0).getAsJsonObject().get("idx").getAsInt());
                        }
                        r.add("value", m.has("options") ? new com.google.gson.JsonPrimitive(0) : v);
                        g.send(r);
                        return false;
                    }
                    if (!"prompt".equals(t) && !"promptUpdate".equals(t)) {
                        return false;
                    }
                    final String kind = m.get("kind").getAsString();
                    if ("priority".equals(kind) && g.stackSize() == 0) {
                        return g.cards.containsKey(duress) && g.cards.get(duress).has("zone")
                                && "Graveyard".equals(g.cards.get(duress).get("zone").getAsString());
                    }
                    final boolean pick = m.has("selectable") && m.getAsJsonArray("selectable").size() > 0;
                    final boolean ok = "payMana".equals(kind) || "confirm".equals(kind) || "priority".equals(kind);
                    if (!"chooseTargets".equals(kind) && !ok && !pick || !g.firstActOn(m)) {
                        return false;
                    }
                    if ("chooseTargets".equals(kind)) {
                        g.send(act(m, "player", "player", opp));
                    } else if (ok) {
                        final JsonObject a = new JsonObject();
                        a.addProperty("t", "act");
                        a.addProperty("pid", m.get("pid").getAsLong());
                        a.addProperty("kind", "ok");
                        g.send(a);
                    } else {
                        g.send(act(m, "card", "card", m.getAsJsonArray("selectable").get(0).getAsString()));
                    }
                    return false;
                });
                final JsonArray hand = g.players.getAsJsonObject(opp).getAsJsonObject("zones").getAsJsonArray("hand");
                int known = 0;
                for (final JsonElement id : hand) {
                    if (id.getAsString().startsWith("c")) {
                        known++;
                    }
                }
                assertTrue(hand.size() > 0 && known == hand.size(), "opponent's hand after Duress: " + hand);
            } catch (final AssertionError e) {
                ConcedeTest.dumpThreads();
                throw e;
            }
        }
    }

    /** After Duress, Chittering Rats makes the AI put a card of its own choice on top: nothing sent to me may tell which. */
    @Test
    public void aSecretPutBackHidesTheHandAgain() throws Exception {
        try (AutoPassTest.Game g = new AutoPassTest.Game("reveal-put-back.txt", false)) {
            try {
                final String opp = "p0".equals(g.viewer) ? "p1" : "p0";
                final List<String> fromIds = new ArrayList<>();
                final JsonObject p = cast(g, g.awaitPriority(), g.cardNamed("Duress"), opp, fromIds);
                assertEquals(known(zone(g, opp, "hand")), 3, "opponent's hand after Duress: " + zone(g, opp, "hand"));
                cast(g, p, g.cardNamed("Chittering Rats"), opp, fromIds);
                assertEquals(zone(g, opp, "hand").size(), 2);
                assertEquals(known(zone(g, opp, "hand")), 0, "the cards that stayed name the one put back: " + zone(g, opp, "hand"));
                assertEquals(fromIds.size(), 1);
                assertTrue(fromIds.get(0).startsWith("x"), "the beat names the card put back: " + fromIds);
                assertTrue(zone(g, opp, "library").get(0).getAsString().startsWith("x"), "the card put back is named on the library");
            } catch (final AssertionError e) {
                ConcedeTest.dumpThreads();
                throw e;
            }
        }
    }

    private static JsonArray zone(final AutoPassTest.Game g, final String player, final String zone) {
        return g.players.getAsJsonObject(player).getAsJsonObject("zones").getAsJsonArray(zone);
    }

    private static int known(final JsonArray ids) {
        int n = 0;
        for (final JsonElement id : ids) {
            n += id.getAsString().startsWith("c") ? 1 : 0;
        }
        return n;
    }

    /** Cast {@code card} and answer everything until the stack is empty again; collects the toLibrary beats' fromIds. */
    private static JsonObject cast(final AutoPassTest.Game g, final JsonObject p, final String card, final String opp, final List<String> fromIds) throws Exception {
        g.send(act(p, "card", "card", card));
        final boolean[] cast = { false };
        return g.await(m -> {
            final String t = m.get("t").getAsString();
            if ("beat".equals(t) && "toLibrary".equals(m.get("kind").getAsString())) {
                fromIds.add(m.get("fromId").getAsString());
            }
            if ("ask".equals(t)) {
                final JsonObject r = new JsonObject();
                r.addProperty("t", "reply");
                r.addProperty("id", m.get("id").getAsString());
                final JsonArray v = new JsonArray();
                if (m.has("items") && m.getAsJsonArray("items").size() > 0) {
                    v.add(m.getAsJsonArray("items").get(0).getAsJsonObject().get("idx").getAsInt());
                }
                r.add("value", m.has("options") ? new com.google.gson.JsonPrimitive(0) : v);
                g.send(r);
                return false;
            }
            if (!"prompt".equals(t) && !"promptUpdate".equals(t)) {
                return false;
            }
            final String kind = m.get("kind").getAsString();
            if ("priority".equals(kind) && g.stackSize() == 0) {
                return cast[0];
            }
            final boolean pick = m.has("selectable") && m.getAsJsonArray("selectable").size() > 0;
            final boolean ok = "payMana".equals(kind) || "confirm".equals(kind) || "priority".equals(kind);
            if (!"chooseTargets".equals(kind) && !ok && !pick || !g.firstActOn(m)) {
                return false;
            }
            cast[0] |= "priority".equals(kind);
            if ("chooseTargets".equals(kind)) {
                g.send(act(m, "player", "player", opp));
            } else if (ok) {
                final JsonObject a = new JsonObject();
                a.addProperty("t", "act");
                a.addProperty("pid", m.get("pid").getAsLong());
                a.addProperty("kind", "ok");
                g.send(a);
            } else {
                g.send(act(m, "card", "card", m.getAsJsonArray("selectable").get(0).getAsString()));
            }
            return false;
        });
    }

    private static JsonObject act(final JsonObject prompt, final String kind, final String key, final String value) {
        final JsonObject a = new JsonObject();
        a.addProperty("t", "act");
        a.addProperty("pid", prompt.get("pid").getAsLong());
        a.addProperty("kind", kind);
        a.addProperty(key, value);
        return a;
    }
}
