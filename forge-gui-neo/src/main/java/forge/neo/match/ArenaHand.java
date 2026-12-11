package forge.neo.match;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import forge.neo.NeoSettings;
import forge.util.MyRandom;

/**
 * Sistema de mano inicial estilo MTG Arena: antes del primer aviso de mulligan,
 * roba una segunda mano de siete cartas entre bastidores, compara ambas manos
 * por lo cerca que esta su numero de tierras de la proporcion del mazo, se queda
 * con la mejor y devuelve el resto a la biblioteca antes de empezar los mulligans.
 */
public final class ArenaHand {

    /** Propiedad del sistema para activar o desactivar en pruebas ({@code -Dneo.arenaHand=true|false}). */
    public static final String SYS_PROP = "neo.arenaHand";

    private static final Map<Game, Set<Integer>> SMOOTHED =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Boolean testOverride;
    private static volatile String lastSummaryForTest;

    private ArenaHand() {
    }

    public static boolean isEnabled() {
        final Boolean ov = testOverride;
        if (ov != null) {
            return ov;
        }
        final String prop = System.getProperty(SYS_PROP, "");
        if (!prop.isBlank()) {
            return Boolean.parseBoolean(prop.trim());
        }
        return NeoSettings.arenaHand();
    }

    static void setTestOverride(final Boolean enabled) {
        testOverride = enabled;
        lastSummaryForTest = null;
    }

    static String lastSummaryForTest() {
        return lastSummaryForTest;
    }

    /**
     * Si es el primer aviso de mulligan de este jugador en esta partida
     * ({@code cardsToReturn == 0}), evalua dos manos de 7 cartas y deja la
     * mejor en la mano antes de mostrar el dialogo de mulligan.
     */
    public static void smoothIfFirstPrompt(final Player p, final int cardsToReturn) {
        if (!isEnabled() || p == null || cardsToReturn > 0) {
            return;
        }
        final Game game = p.getGame();
        if (game == null) {
            return;
        }
        final Set<Integer> seen = SMOOTHED.computeIfAbsent(game,
                g -> Collections.synchronizedSet(new HashSet<>()));
        if (!seen.add(p.getId())) {
            return;
        }

        final List<Card> handA = new ArrayList<>(p.getCardsIn(ZoneType.Hand));
        final List<Card> lib = new ArrayList<>(p.getCardsIn(ZoneType.Library));
        if (handA.size() != 7 || lib.size() < 7) {
            return;
        }

        final List<Card> all = new ArrayList<>(handA.size() + lib.size());
        all.addAll(handA);
        all.addAll(lib);

        final int totalLands = countLands(all);
        final double idealLands = 7.0 * totalLands / all.size();

        final List<Card> shuffled = new ArrayList<>(all);
        Collections.shuffle(shuffled, MyRandom.getRandom());
        final List<Card> handB = new ArrayList<>(shuffled.subList(0, 7));

        final int landsA = countLands(handA);
        final int landsB = countLands(handB);
        final double diffA = Math.abs(landsA - idealLands);
        final double diffB = Math.abs(landsB - idealLands);

        final boolean pickB = diffB < diffA - 1e-9
                || (Math.abs(diffB - diffA) <= 1e-9 && avgSpellCmc(handB) < avgSpellCmc(handA) - 1e-9);

        lastSummaryForTest = "A=" + landsA + ",B=" + landsB + ",ideal="
                + String.format(java.util.Locale.ROOT, "%.2f", idealLands)
                + ",picked=" + (pickB ? "B" : "A");

        if (!pickB) {
            return;
        }

        // Devolver la mano A a la biblioteca y mover la mano B a la mano.
        for (final Card c : handA) {
            game.getAction().moveTo(ZoneType.Library, c, null, AbilityKey.newMap());
        }
        for (final Card c : handB) {
            game.getAction().moveTo(ZoneType.Hand, c, null, AbilityKey.newMap());
        }
        p.shuffle(null);
    }

    private static int countLands(final List<Card> cards) {
        int n = 0;
        for (final Card c : cards) {
            if (c != null && c.isLand()) {
                n++;
            }
        }
        return n;
    }

    private static double avgSpellCmc(final List<Card> cards) {
        int sum = 0;
        int count = 0;
        for (final Card c : cards) {
            if (c != null && !c.isLand()) {
                sum += c.getCMC();
                count++;
            }
        }
        return count == 0 ? 0.0 : (double) sum / count;
    }
}
