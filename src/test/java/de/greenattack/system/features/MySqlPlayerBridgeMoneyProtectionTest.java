package de.greenattack.system.features;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MySqlPlayerBridgeMoneyProtectionTest {

   @Test
   void blocksNonForcedMoneyPushWhileSyncingOrBeforeLoadCompletes() {
      assertFalse(MySqlPlayerBridgeFeature.shouldAcceptMoneyPush(false, true, true, false));
      assertFalse(MySqlPlayerBridgeFeature.shouldAcceptMoneyPush(false, false, true, false));
      assertFalse(MySqlPlayerBridgeFeature.shouldAcceptMoneyPush(false, true, true, true));
   }

   @Test
   void allowsMoneyPushOnceLoadedOrWhenForcedByAdminCommand() {
      assertTrue(MySqlPlayerBridgeFeature.shouldAcceptMoneyPush(false, false, true, true));
      assertTrue(MySqlPlayerBridgeFeature.shouldAcceptMoneyPush(false, false, false, false));
      assertTrue(MySqlPlayerBridgeFeature.shouldAcceptMoneyPush(true, true, true, false));
      assertTrue(MySqlPlayerBridgeFeature.shouldAcceptMoneyPush(true, false, true, false));
   }

   @Test
   void serverSwitchHandoffWindowCoversCleanShutdownSave() {
      assertTrue(MySqlPlayerBridgeFeature.SERVER_SWITCH_WAIT_MAX_MS >= 6000L);
      assertTrue(MySqlPlayerBridgeFeature.SERVER_SWITCH_STALE_MS >= 15000L);
   }

   @Test
   void disabledEconomyProviderNeverWritesFakeZeroOnShutdown() {
      assertTrue(MySqlPlayerBridgeFeature.captureMoneyValue(false, 0.0).isEmpty());
      assertTrue(MySqlPlayerBridgeFeature.captureMoneyValue(false, 21124.57).isEmpty());
      assertTrue(MySqlPlayerBridgeFeature.captureMoneyValue(true, Double.NaN).isEmpty());
      assertTrue(MySqlPlayerBridgeFeature.captureMoneyValue(true, -5.0).isEmpty());
      var valid = MySqlPlayerBridgeFeature.captureMoneyValue(true, 21124.57);
      assertTrue(valid.containsKey("money"));
      org.junit.jupiter.api.Assertions.assertEquals(21124.57, (Double) valid.get("money"), 0.0001);
   }
}
