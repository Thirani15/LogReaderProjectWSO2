import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LogSearcher utility to read and filter WSO2 Carbon logs based on a specific search term.
 */
public class LogSearcherUtils {

    // --- Global Counters for Debugging ---
    private static int matchCheckCount = 0;
    private static int unmatchedLineCount = 0;

    // --- Data Structure for a Log Entry (Mutable for multi-line messages) ---
    public static class LogEntry {
        private final String timestamp;
        private final String level;
        private final String thread;
        private final String sourceClass;
        private StringBuilder message; 

        public LogEntry(String timestamp, String level, String thread, String sourceClass, String message) {
            this.timestamp = timestamp;
            this.level = level;
            this.thread = thread;
            this.sourceClass = sourceClass;
            this.message = new StringBuilder(message != null ? message : "");
        }

        public String getLevel() { return level; }
        public String getSourceClass() { return sourceClass; }
        public String getMessage() { return message.toString(); }

        public String getHeaderMessage() {
            String fullMessage = message.toString().trim();
            return fullMessage.split("\n", 2)[0];
        }

        public void appendMessage(String line) {
            this.message.append("\n").append(line);
        }

        @Override
        public String toString() {
            String color = "";
            if (level.equalsIgnoreCase("ERROR") || level.equalsIgnoreCase("FATAL")) {
                color = "\u001B[31m"; // Red
            } else if (level.equalsIgnoreCase("WARN")) {
                color = "\u001B[33m"; // Yellow
            } else if (level.equalsIgnoreCase("INFO")) {
                color = "\u001B[32m"; // Green
            }
            String reset = "\u001B[0m";

            String outputMessage = message.toString().trim();
            
            String header = String.format("[%s] [%-5s] {Thread: %s} %s:", 
                timestamp, level, thread, sourceClass);
            
            if (outputMessage.contains("\n")) {
                 String[] parts = outputMessage.split("\n", 2);
                 String headerLine = parts[0];
                 String stackTrace = parts.length > 1 ? parts[1] : "";
                 
                 return color + header + " " + headerLine + reset + 
                    "\n" + color + stackTrace + reset;
            } else {
                 return color + header + " " + outputMessage + reset;
            }
        }
    }

    // --- Log Parsing Component (using the validated Regex) ---
    
    private static final String LOG_PATTERN =
            "^TID:\\s*\\[(.*?)\\]\\s*\\[(.*?)\\]\\s*" + 
            "\\[(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2},\\d{3})\\]\\s+" + 
            "(.*?)\\s+" +
            "\\{(.*?)\\}\\s*" + 
            "-\\s*(.*)$";

    private static final Pattern PATTERN = Pattern.compile(LOG_PATTERN);

    public static LogEntry parseLogHeader(String logLine) {
        if (logLine == null || logLine.isBlank()) {
            return null;
        }
        Matcher matcher = PATTERN.matcher(logLine);
        if (matcher.matches()) {
            return new LogEntry(
                matcher.group(3), // timestamp
                matcher.group(4).trim(), // level
                matcher.group(1), // thread (TID [-1])
                matcher.group(5), // sourceClass (in {})
                matcher.group(6)  // message
            );
        } 
        return null;
    }
    
    /**
     * Reads the entire log file from the beginning (0) and prints all matching entries.
     * @param filePath The full path to the log file.
     * @param searchTerm The keyword or phrase to filter log messages by.
     */
    public static void searchAndPrint(String filePath, String searchTerm) {
        final File file = new File(filePath);
        final String lowerCaseSearchTerm = searchTerm.toLowerCase();
        
        System.out.println("\n--- Starting Targeted Log Search ---");
        System.out.println("File: " + filePath);
        System.out.println("Search Term: \"" + searchTerm + "\" (Case-insensitive in header fields)");
        
        if (!file.exists() || file.isDirectory()) {
             System.err.println("Search FAILED: The file path provided is either not a file or does not exist.");
             return;
        }

        try (
            FileInputStream fis = new FileInputStream(file);
            InputStreamReader isr = new InputStreamReader(fis, StandardCharsets.UTF_8);
            BufferedReader reader = new BufferedReader(isr)
        ) {
            
            String line = null;
            LogEntry currentEntry = null;
            int matchesFound = 0;
            
            // Read all lines from the start (0)
            while ((line = reader.readLine()) != null) {
                
                LogEntry newEntry = parseLogHeader(line);

                if (newEntry != null) {
                    // New header found: Check and print the previous entry before replacing
                    if (currentEntry != null) {
                        if (checkMatch(currentEntry, lowerCaseSearchTerm)) {
                            System.out.println("------------------------------------");
                            System.out.println("MATCH FOUND (Check #"+(++matchCheckCount)+"):");
                            System.out.println(currentEntry);
                            System.out.println("------------------------------------");
                            matchesFound++;
                        }
                    }
                    currentEntry = newEntry; 
                } else if (currentEntry != null) {
                    // Continuation line (stack trace)
                    currentEntry.appendMessage(line);
                } else {
                    // Handle unmatched lines that are not part of an existing entry
                    if (unmatchedLineCount < 5) {
                        System.out.println("[WARNING] Skipping unmatched line (non-header): " + line);
                    } else if (unmatchedLineCount == 5) {
                        System.out.println("[WARNING] (Suppressing further unmatched lines for brevity...)");
                    }
                    unmatchedLineCount++;
                }
            }
            
            // Final check and print for the last buffered entry
            if (currentEntry != null) {
                if (checkMatch(currentEntry, lowerCaseSearchTerm)) {
                    System.out.println("------------------------------------");
                    System.out.println("MATCH FOUND (Check #"+(++matchCheckCount)+"):");
                    System.out.println(currentEntry);
                    System.out.println("------------------------------------");
                    matchesFound++;
                }
            }

            System.out.println("\n--- Targeted Log Search Finished: Found " + matchesFound + " matches. ---\n");

        } catch (IOException e) {
            System.err.println("Error reading log file: " + e.getMessage());
        }
    }
    
    /**
     * Internal filtering logic.
     */
    private static boolean checkMatch(LogEntry entry, String lowerCaseSearchTerm) {
         if (entry == null) return false; 
         
         return entry.getLevel().toLowerCase().contains(lowerCaseSearchTerm) ||
             entry.getSourceClass().toLowerCase().contains(lowerCaseSearchTerm) ||
             entry.getHeaderMessage().toLowerCase().contains(lowerCaseSearchTerm);
    }
}