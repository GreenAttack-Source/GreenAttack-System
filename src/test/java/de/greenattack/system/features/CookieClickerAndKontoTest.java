package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.greenattack.system.features.CookieClickerFeature.AutoClickerConfig;
import de.greenattack.system.features.CookieClickerFeature.AutoClickerState;
import de.greenattack.system.features.CookieClickerFeature.AutoClickerVerdict;
import de.greenattack.system.features.CookieClickerFeature.BlockKey;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CookieClickerAndKontoTest {

   @Test
   void normalHumanClickingWithNaturalJitterIsAllowed() {
      AutoClickerConfig cfg = AutoClickerConfig.defaults();
      AutoClickerState state = new AutoClickerState();

      // Realistic human jitter around ~8 CPS (intervals varying naturally between 95ms and 165ms)
      long[] intervals = {120, 145, 98, 160, 112, 134, 152, 103, 141, 118, 158, 107, 139, 125, 165, 110, 148, 99, 132, 155};
      long now = 10_000L;
      for (long dt : intervals) {
         now += dt;
         AutoClickerVerdict verdict = CookieClickerFeature.evaluateClick(state, now, cfg);
         assertFalse(verdict.blocked(), "Legitimate human click at dt=" + dt + "ms should not be blocked: " + verdict.reason());
      }
   }

   @Test
   void excessiveCpsAutoClickerIsBlockedAndLockedOut() {
      AutoClickerConfig cfg = AutoClickerConfig.defaults();
      AutoClickerState state = new AutoClickerState();

      // 20 CPS clicker (every 50ms) -> exceeds max-cps (14) within 1 second
      long now = 20_000L;
      AutoClickerVerdict flagged = null;
      for (int i = 0; i < 20; i++) {
         now += 50L;
         AutoClickerVerdict v = CookieClickerFeature.evaluateClick(state, now, cfg);
         if (v.blocked() && v.newlyFlagged()) {
            flagged = v;
            break;
         }
      }
      assertNotNull(flagged, "20 CPS auto-clicker must be detected and blocked");
      assertTrue(flagged.lockoutRemainingSeconds() >= cfg.lockoutSeconds());

      // Subsequent clicks during lockout remain blocked
      AutoClickerVerdict duringLock = CookieClickerFeature.evaluateClick(state, now + 2000L, cfg);
      assertTrue(duringLock.blocked());
      assertFalse(duringLock.newlyFlagged());

      // After lockout expires, normal clicks work again
      AutoClickerVerdict afterLock = CookieClickerFeature.evaluateClick(state, now + (cfg.lockoutSeconds() + 2L) * 1000L, cfg);
      assertFalse(afterLock.blocked(), "Player should be allowed to click again after lockout ends");
   }

   @Test
   void roboticConstantIntervalMacroAtLowCpsIsBlockedAsCheat() {
      AutoClickerConfig cfg = AutoClickerConfig.defaults();
      AutoClickerState state = new AutoClickerState();

      // Steady 10 CPS macro (100ms, 101ms, 100ms, 99ms...) — below maxCps (14), but robotic variance!
      long[] macroIntervals = {100, 100, 101, 100, 99, 100, 100, 101, 100, 100, 99, 100, 100, 101};
      long now = 50_000L;
      AutoClickerVerdict flagged = null;
      for (long dt : macroIntervals) {
         now += dt;
         AutoClickerVerdict v = CookieClickerFeature.evaluateClick(state, now, cfg);
         if (v.blocked() && v.newlyFlagged()) {
            flagged = v;
            break;
         }
      }
      assertNotNull(flagged, "Constant-interval 10 CPS macro must be detected as Auto-Clicker");
      assertTrue(flagged.reason().toLowerCase().contains("auto-clicker"), "Expected auto-clicker reason, got: " + flagged.reason());
   }

   @Test
   void subHumanBurstIntervalIsBlockedImmediately() {
      AutoClickerConfig cfg = AutoClickerConfig.defaults();
      AutoClickerState state = new AutoClickerState();

      assertFalse(CookieClickerFeature.evaluateClick(state, 1000L, cfg).blocked());
      AutoClickerVerdict v = CookieClickerFeature.evaluateClick(state, 1010L, cfg); // 10ms gap = 100 CPS burst
      assertTrue(v.blocked());
      assertTrue(v.newlyFlagged());
   }

   @Test
   void blockKeyRoundTripSerialization() {
      BlockKey key = new BlockKey("world_lobby", -42, 68, 129);
      BlockKey parsed = BlockKey.parse(key.serialize());
      assertEquals(key, parsed);
      assertNull(BlockKey.parse("invalid;only;three"));
      assertNull(BlockKey.parse("world;notanint;1;2"));
   }

   @Test
   void kontoRoundingAndClanWithdrawPermissionAreConsistent() {
      assertEquals(12.35, KontoFeature.round2(12.345), 0.0001);
      assertEquals(0.0, KontoFeature.round2(Double.NaN), 0.0001);
      assertEquals(0.0, KontoFeature.round2(Double.POSITIVE_INFINITY), 0.0001);

      assertTrue(ClanModel.PERMISSIONS.contains("konto_withdraw"), "ClanModel must include konto_withdraw permission");
      assertEquals("Clan-Konto auszahlen", ClanModel.permissionLabel("konto_withdraw"));

      Set<String> parsed = ClanModel.parsePermissions("members_view, konto_withdraw, unknown_perm");
      assertTrue(parsed.contains("konto_withdraw"));
      assertTrue(parsed.contains("members_view"));
      assertFalse(parsed.contains("unknown_perm"));
      assertEquals("members_view,konto_withdraw", ClanModel.joinPermissions(parsed));
   }
}
