package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class TradeFeatureTest {

   @Test
   void leftSlotMappingAndSafeCurrencyAdjustmentsPreventNegativeOrOverCap() {
      assertEquals(0, TradeFeature.leftSlotToIndex(0));
      assertEquals(3, TradeFeature.leftSlotToIndex(3));
      assertEquals(4, TradeFeature.leftSlotToIndex(9));
      assertEquals(15, TradeFeature.leftSlotToIndex(30));
      assertEquals(-1, TradeFeature.leftSlotToIndex(4));
      assertEquals(-1, TradeFeature.leftSlotToIndex(5));

      assertEquals(100.0, TradeFeature.adjustAmount(0.0, 100.0, 500.0), 0.001);
      assertEquals(500.0, TradeFeature.adjustAmount(450.0, 100.0, 500.0), 0.001);
      assertEquals(0.0, TradeFeature.adjustAmount(50.0, -100.0, 500.0), 0.001);

      assertEquals(10L, TradeFeature.adjustCrystals(0L, 10L, 50L));
      assertEquals(50L, TradeFeature.adjustCrystals(45L, 10L, 50L));
      assertEquals(0L, TradeFeature.adjustCrystals(5L, -10L, 50L));
   }
}
