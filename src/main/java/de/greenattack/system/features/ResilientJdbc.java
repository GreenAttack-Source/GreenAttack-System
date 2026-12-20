package de.greenattack.system.features;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;

/**
 * Robuste JDBC-Verbindungshilfe für alle MySQL-/MariaDB-Features:
 * - Merkt sich die zuletzt erfolgreich aufgelöste IP pro Hostname (DNS-Fallback bei "Temporary failure in name resolution").
 * - Wiederholt transiente Verbindungs-/Netzwerkfehler automatisch mit kurzem Backoff.
 * - Liefert kompakte Einzeiler-Beschreibungen für transiente Netzwerkaussetzer statt 50-zeiliger Stacktraces.
 */
public final class ResilientJdbc {
   private static final Pattern JDBC_HOST_PATTERN = Pattern.compile(
      "^(jdbc:(?:mysql|mariadb)://)([^/:?,\\[\\]\\s]+)((?::\\d+)?(?:/[^?]*)?(?:\\?.*)?)$",
      Pattern.CASE_INSENSITIVE
   );
   private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(?:\\.\\d{1,3}){3}$");
   private static final long[] ASYNC_BACKOFF_MS = {250L, 650L};
   private static final long[] MAIN_THREAD_BACKOFF_MS = {120L};
   private static final Map<String, String> LAST_KNOWN_IPS = new ConcurrentHashMap<>();

   @FunctionalInterface
   public interface DnsResolver {
      String resolve(String host) throws UnknownHostException;
   }

   @FunctionalInterface
   public interface ConnectionOpener {
      Connection open(String url, String user, String password) throws SQLException;
   }

   @FunctionalInterface
   public interface SqlOperation<T> {
      T execute() throws SQLException;
   }

   private ResilientJdbc() {
   }

   public static Connection getConnection(String url, String user, String password) throws SQLException {
      return getConnection(
         url,
         user,
         password,
         LAST_KNOWN_IPS,
         host -> InetAddress.getByName(host).getHostAddress(),
         DriverManager::getConnection,
         isPrimaryServerThread() ? MAIN_THREAD_BACKOFF_MS : ASYNC_BACKOFF_MS
      );
   }

   public static Connection getConnection(
      String url,
      String user,
      String password,
      Map<String, String> ipCache,
      DnsResolver resolver,
      ConnectionOpener opener,
      long[] backoffMs
   ) throws SQLException {
      if (url == null || url.isBlank()) {
         throw new SQLException("JDBC-URL ist leer.");
      }
      String host = extractSingleHost(url);
      String hostKey = host == null ? null : host.toLowerCase(Locale.ROOT);
      int maxAttempts = 1 + (backoffMs == null ? 0 : backoffMs.length);
      SQLException lastError = null;

      for (int attempt = 1; attempt <= maxAttempts; attempt++) {
         String targetUrl = url;
         if (host != null && resolver != null && ipCache != null) {
            try {
               String resolvedIp = resolver.resolve(host);
               if (resolvedIp != null && !resolvedIp.isBlank()) {
                  ipCache.put(hostKey, resolvedIp.trim());
               }
            } catch (UnknownHostException dnsFailure) {
               String cachedIp = ipCache.get(hostKey);
               if (cachedIp != null && !cachedIp.isBlank()) {
                  targetUrl = replaceHostWithCachedIp(url, cachedIp);
               }
            }
         }

         try {
            return opener.open(targetUrl, user, password);
         } catch (SQLException ex) {
            lastError = ex;
            if (targetUrl.equals(url) && hostKey != null && ipCache != null && hasUnknownHostCause(ex)) {
               String cachedIp = ipCache.get(hostKey);
               if (cachedIp != null && !cachedIp.isBlank()) {
                  String fallbackUrl = replaceHostWithCachedIp(url, cachedIp);
                  if (!fallbackUrl.equals(url)) {
                     try {
                        return opener.open(fallbackUrl, user, password);
                     } catch (SQLException fallbackEx) {
                        lastError = fallbackEx;
                     }
                  }
               }
            }

            if (attempt < maxAttempts && isTransientConnectionError(lastError)) {
               long sleepMs = backoffMs[attempt - 1];
               if (sleepMs > 0L) {
                  try {
                     Thread.sleep(sleepMs);
                  } catch (InterruptedException interrupted) {
                     Thread.currentThread().interrupt();
                     throw lastError;
                  }
               }
               continue;
            }
            throw lastError;
         }
      }
      throw lastError != null ? lastError : new SQLException("Unbekannter Datenbank-Verbindungsfehler.");
   }

   public static <T> T executeWithRetry(SqlOperation<T> operation) throws SQLException {
      try {
         return operation.execute();
      } catch (SQLException first) {
         if (!isTransientConnectionError(first)) {
            throw first;
         }
         if (!isPrimaryServerThread()) {
            try {
               Thread.sleep(200L);
            } catch (InterruptedException interrupted) {
               Thread.currentThread().interrupt();
               throw first;
            }
         }
         return operation.execute();
      }
   }

   public static String extractSingleHost(String jdbcUrl) {
      if (jdbcUrl == null) {
         return null;
      }
      Matcher matcher = JDBC_HOST_PATTERN.matcher(jdbcUrl.trim());
      if (!matcher.matches()) {
         return null;
      }
      String host = matcher.group(2).trim();
      if (host.isEmpty() || host.equalsIgnoreCase("localhost") || IPV4_LITERAL.matcher(host).matches()) {
         return null;
      }
      return host;
   }

   public static String replaceHostWithCachedIp(String jdbcUrl, String cachedIp) {
      if (jdbcUrl == null || cachedIp == null || cachedIp.isBlank()) {
         return jdbcUrl;
      }
      String trimmed = jdbcUrl.trim();
      String lower = trimmed.toLowerCase(Locale.ROOT);
      if (lower.contains("sslmode=verify_identity")) {
         return trimmed;
      }
      Matcher matcher = JDBC_HOST_PATTERN.matcher(trimmed);
      if (!matcher.matches()) {
         return trimmed;
      }
      String rewritten = matcher.group(1) + cachedIp.trim() + matcher.group(3);
      if (rewritten.regionMatches(true, 0, "jdbc:mysql:", 0, 11)
         && !rewritten.toLowerCase(Locale.ROOT).contains("allowpublickeyretrieval=")) {
         rewritten += (rewritten.contains("?") ? "&" : "?") + "allowPublicKeyRetrieval=true";
      }
      return rewritten;
   }

   public static boolean hasUnknownHostCause(Throwable throwable) {
      Throwable current = throwable;
      for (int depth = 0; current != null && depth < 16; depth++) {
         if (current instanceof UnknownHostException) {
            return true;
         }
         String msg = current.getMessage();
         if (msg != null && msg.toLowerCase(Locale.ROOT).contains("temporary failure in name resolution")) {
            return true;
         }
         Throwable next = current.getCause();
         if (next == current) {
            break;
         }
         current = next;
      }
      return false;
   }

   public static boolean isTransientConnectionError(Throwable throwable) {
      Throwable current = throwable;
      for (int depth = 0; current != null && depth < 16; depth++) {
         if (current instanceof UnknownHostException
            || current instanceof SocketTimeoutException
            || current instanceof ConnectException
            || current instanceof NoRouteToHostException
            || current instanceof EOFException
            || current instanceof SQLTransientException) {
            return true;
         }
         if (current instanceof SQLException sqlEx) {
            String state = sqlEx.getSQLState();
            if (state != null && state.startsWith("08")) {
               return true;
            }
         }
         String simpleName = current.getClass().getSimpleName();
         if (simpleName.contains("CommunicationsException")) {
            return true;
         }
         String msg = current.getMessage();
         if (msg != null) {
            String lower = msg.toLowerCase(Locale.ROOT);
            if (lower.contains("communications link failure")
               || lower.contains("temporary failure in name resolution")
               || lower.contains("connection reset")
               || lower.contains("connection timed out")
               || lower.contains("connection refused")
               || lower.contains("broken pipe")
               || lower.contains("server shutdown")
               || lower.contains("too many connections")
               || lower.contains("could not create connection to database server")
               || lower.contains("no operations allowed after connection closed")) {
               return true;
            }
         }
         Throwable next = current.getCause();
         if (next == current) {
            break;
         }
         current = next;
      }
      return false;
   }

   public static String describeCompact(Throwable throwable) {
      if (throwable == null) {
         return "Unbekannter Fehler";
      }
      Throwable root = throwable;
      for (int depth = 0; root.getCause() != null && root.getCause() != root && depth < 16; depth++) {
         root = root.getCause();
      }
      String msg = root.getMessage();
      if (msg == null || msg.isBlank()) {
         msg = throwable.getMessage();
      }
      String singleLine = msg == null ? "" : msg.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
      return singleLine.isEmpty() ? root.getClass().getSimpleName() : (root.getClass().getSimpleName() + ": " + singleLine);
   }

   private static boolean isPrimaryServerThread() {
      try {
         return Bukkit.getServer() != null && Bukkit.isPrimaryThread();
      } catch (Throwable ignored) {
         return false;
      }
   }
}
