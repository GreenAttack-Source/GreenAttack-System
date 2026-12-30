package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class ClanCrossServerPresenceAndChunksTest {

   @Test
   void memberListShowsGreenDotAndServerOnlyWhenOnline() {
      assertEquals(
         "&a● &fCediber &8(Co-Owner) &8• &aSurvival",
         ClanFeature.formatMemberListEntry(true, "Cediber", "Co-Owner", "Survival")
      );
      assertEquals(
         "&a● &fAQUVEX_THUNDER &8(Owner) &8• &aLobby",
         ClanFeature.formatMemberListEntry(true, "AQUVEX_THUNDER", "Owner", "Lobby")
      );
      assertEquals(
         "&a● &fSpieler &8(Member)",
         ClanFeature.formatMemberListEntry(true, "Spieler", "Member", "")
      );
      // Offline darf niemals grün leuchten und niemals einen Server anzeigen
      assertEquals(
         "&8● &fHckrJT123 &8(helfer)",
         ClanFeature.formatMemberListEntry(false, "HckrJT123", "helfer", "Survival")
      );
      // Chat-Suffix für /clan members & /clan subgroups members
      assertEquals(" &8• &aLobby", ClanFeature.formatChatServerSuffix(true, "Lobby"));
      assertEquals(" &8• &aSurvival", ClanFeature.formatChatServerSuffix(true, "Survival"));
      assertEquals("", ClanFeature.formatChatServerSuffix(false, "Survival"));
      assertEquals("", ClanFeature.formatChatServerSuffix(true, ""));
   }

   @Test
   void crossServerClanChunksCombineLocalAndRemoteAccurately() {
      // Lobby (0 lokal) + Survival (14 remote) -> 14 Clan-Chunks
      assertEquals(14, ClanFeature.combineChunkCounts(0, 14));
      // Survival (14 lokal) + Lobby (0 remote) -> 14 Clan-Chunks
      assertEquals(14, ClanFeature.combineChunkCounts(14, 0));
      // Mehrere Survival-Server kombiniert
      assertEquals(19, ClanFeature.combineChunkCounts(12, 7));
      // Negative Werte werden sicher auf 0 geklemmt
      assertEquals(5, ClanFeature.combineChunkCounts(-2, 5));
   }
}
