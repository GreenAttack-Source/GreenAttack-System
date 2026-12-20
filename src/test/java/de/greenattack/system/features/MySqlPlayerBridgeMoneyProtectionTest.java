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
}
