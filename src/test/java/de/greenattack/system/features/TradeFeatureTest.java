package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class TradeFeatureTest {

   @Test
   void leftSlotMappingAndSafeMoneyAdjustmentsPreventNegativeOrOverCap() {
      assertEquals(0, TradeFeature.leftSlotToIndex(0));
      assertEquals(3, TradeFeature.leftSlotToIndex(3));
      assertEquals(4, TradeFeature.leftSlotToIndex(9));
      assertEquals(15, TradeFeature.leftSlotToIndex(30));
      assertEquals(-1, TradeFeature.leftSlotToIndex(4));
      assertEquals(-1, TradeFeature.leftSlotToIndex(5));

      assertEquals(100.0, TradeFeature.adjustAmount(0.0, 100.0, 500.0), 0.001);
      assertEquals(500.0, TradeFeature.adjustAmount(450.0, 100.0, 500.0), 0.001);
      assertEquals(0.0, TradeFeature.adjustAmount(50.0, -100.0, 500.0), 0.001);
   }

   @Test
   void anvilMoneyParserSupportsPayLikePlainAndSuffixedNumbers() {
      assertEquals(0.0, TradeFeature.parseMoneyInput("0"), 0.0001);
      assertEquals(500.0, TradeFeature.parseMoneyInput("500"), 0.0001);
      assertEquals(1250.5, TradeFeature.parseMoneyInput("1250,50"), 0.0001);
      assertEquals(1_000.0, TradeFeature.parseMoneyInput("1k"), 0.0001);
      assertEquals(2_500.0, TradeFeature.parseMoneyInput("2.5K"), 0.0001);
      assertEquals(1_500_000.0, TradeFeature.parseMoneyInput("1,5m"), 0.0001);
      assertEquals(2_000_000_000.0, TradeFeature.parseMoneyInput("2B"), 0.0001);
      assertEquals(1_000_000_000_000.0, TradeFeature.parseMoneyInput("1t"), 0.0001);
      assertEquals(750.0, TradeFeature.parseMoneyInput(" 750 $ "), 0.0001);

      assertTrue(Double.isNaN(TradeFeature.parseMoneyInput(null)));
      assertTrue(Double.isNaN(TradeFeature.parseMoneyInput("")));
      assertTrue(Double.isNaN(TradeFeature.parseMoneyInput("   ")));
      assertTrue(Double.isNaN(TradeFeature.parseMoneyInput("-100")));
      assertTrue(Double.isNaN(TradeFeature.parseMoneyInput("abc")));
      assertTrue(Double.isNaN(TradeFeature.parseMoneyInput("10x")));
   }

   @Test
   void stackSplitAndBottomOnlyDragHelpersWorkAccurately() {
      assertEquals(0, TradeFeature.computeHalfPickup(0));
      assertEquals(1, TradeFeature.computeHalfPickup(1));
      assertEquals(1, TradeFeature.computeHalfPickup(2));
      assertEquals(2, TradeFeature.computeHalfPickup(3));
      assertEquals(32, TradeFeature.computeHalfPickup(64));
      assertEquals(32, TradeFeature.computeHalfPickup(63));

      assertTrue(TradeFeature.isBottomOnlyDrag(java.util.Set.of(54, 55, 80), 54));
      assertFalse(TradeFeature.isBottomOnlyDrag(java.util.Set.of(0, 54), 54));
      assertFalse(TradeFeature.isBottomOnlyDrag(java.util.Set.of(5, 6), 54));
      assertFalse(TradeFeature.isBottomOnlyDrag(java.util.Set.of(), 54));
   }
}
