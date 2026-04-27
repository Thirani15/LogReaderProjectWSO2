import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LogSearcher {

    // --- Global Counters for Debugging ---
    private static int matchCheckCount = 0;
    private static int unmatchedLineCount = 0;

    // --- Data Structure for a Log Entry (Mutable for multi-line messages) ---
    public static class LogEntry {
        private final String timestamp;
        private final String level;
        // The thread and source class are extracted from the log, even if they are placeholders.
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

        /**
         * Returns only the primary, single-line message from the log header.
         */
        public String getHeaderMessage() {
            String fullMessage = message.toString().trim();
            // Return only the first line of the message (before any stack trace starts)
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

            // Format the output to show the structured header (without the initial TID junk)
            String header = String.format("[%s] [%-5s] {Thread: %s} %s:",
                    timestamp, level, thread, sourceClass);

            if (outputMessage.contains("\n")) {
                String headerLine = outputMessage.split("\n", 2)[0];
                String stackTrace = outputMessage.split("\n", 2).length > 1 ? outputMessage.split("\n", 2)[1] : "";

                return color + header + " " + headerLine + reset +
                        "\n" + color + stackTrace + reset;
            } else {
                return color + header + " " + outputMessage + reset;
            }
        }
    }

    // --- Log Parsing Component ---

    /**
     * Regex pattern to match the user's specific log format:
     * TID: [-1] [] [2025-11-21 08:48:34,917]  WARN {org.wso2.class} - Message
     */
    private static final String LOG_PATTERN =
            // Start of line, capturing TID details
            "^TID:\\s*\\[(.*?)\\]\\s*\\[(.*?)\\]\\s*" +
                    // 1. Timestamp: [YYYY-MM-DD HH:MM:SS,ms]
                    "\\[(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2},\\d{3})\\]\\s+" +
                    // 2. Log Level: WARN or ERROR (captured without brackets)
                    "(.*?)\\s+" +
                    // 3. Source Class (in curly braces {}): {org.wso2.class}
                    "\\{(.*?)\\}\\s*" +
                    // 4. Message Separator and Message: - Message
                    "-\\s*(.*)$";


    private static final Pattern PATTERN = Pattern.compile(LOG_PATTERN);

    public static LogEntry parseLogHeader(String logLine) {
        if (logLine == null || logLine.isBlank()) {
            return null;
        }
        Matcher matcher = PATTERN.matcher(logLine);
        if (matcher.matches()) {
            // Note: Groups 1 and 2 are TID details, but we only use 3, 4, 5, 6
            String threadInfo = matcher.group(1); // TID: [-1]
            String timestamp = matcher.group(3);
            String level = matcher.group(4).trim();
            String sourceClass = matcher.group(5); // The content inside {}
            String message = matcher.group(6);

            // Note: The actual thread ID is often contained in the TID block,
            // but for simplicity, we map the first TID group to 'thread' field.
            return new LogEntry(timestamp, level, threadInfo, sourceClass, message);
        }
        return null;
    }

    // --- Live Tailing and Searching Logic ---

    /**
     * Checks if a LogEntry matches the search term in its *header fields only* and prints it if it does.
     */
    private static void printMatch(LogEntry entry, String lowerCaseSearchTerm) {
        matchCheckCount++;
        if (entry == null) return;

        // Filtering checks only Level, Source Class, and the first line of the Message
        boolean isMatch = entry.getLevel().toLowerCase().contains(lowerCaseSearchTerm) ||
                entry.getSourceClass().toLowerCase().contains(lowerCaseSearchTerm) ||
                entry.getHeaderMessage().toLowerCase().contains(lowerCaseSearchTerm);

        if (isMatch) {
            System.out.println("------------------------------------");
            System.out.println("MATCH FOUND (Check #"+matchCheckCount+"):");
            System.out.println(entry);
            System.out.println("------------------------------------");
        }
    }

    /**
     * Continuously monitors the log file and prints new entries matching the search term.
     * Enforces UTF-8 encoding for reliable reading.
     */
    public static void tailAndSearchLog(String filePath, String searchTerm, boolean startFromBeginning) {
        final File file = new File(filePath);
        final String lowerCaseSearchTerm = searchTerm.toLowerCase();
        long filePointer = 0;
        LogEntry currentEntry = null;

        if (!file.exists() || file.isDirectory()) {
            System.err.println("Error: The file path provided is either not a file or does not exist.");
            System.err.println("Path attempted: " + filePath);
            return;
        }

        System.out.println("\n--- Starting Live Log Monitoring ---");
        System.out.println("Tailing: " + filePath);
        System.out.println("Searching for: \"" + searchTerm + "\" (Case-insensitive) in HEADER FIELDS ONLY.");
        System.out.println("Mode: " + (startFromBeginning ? "READING ENTIRE FILE THEN TAILING" : "TAILING NEW LINES ONLY"));
        System.out.println("Press Ctrl+C to stop.");
        System.out.println("------------------------------------");

        try (RandomAccessFile pointerHandler = new RandomAccessFile(file, "r")) {

            if (!startFromBeginning) {
                filePointer = pointerHandler.length();
            }

            // This loop continuously checks the file for new content
            while (true) {
                long fileLength = file.length();

                if (fileLength > filePointer) {
                    // Use a temporary file stream for reading the chunk with UTF-8 encoding
                    try (
                            FileInputStream fis = new FileInputStream(file);
                            InputStreamReader isr = new InputStreamReader(fis, StandardCharsets.UTF_8);
                            BufferedReader reader = new BufferedReader(isr)
                    ) {
                        // Move the stream to the last known position
                        fis.getChannel().position(filePointer);

                        String line = null;

                        System.out.println("[DEBUG] Reading new chunk starting at pointer " + filePointer);

                        while ((line = reader.readLine()) != null) {

                            LogEntry newEntry = parseLogHeader(line);

                            if (newEntry != null) {
                                printMatch(currentEntry, lowerCaseSearchTerm);
                                currentEntry = newEntry;
                            } else if (currentEntry != null) {
                                // Line did not match header pattern, append as stack trace
                                currentEntry.appendMessage(line);
                            } else {
                                // CRITICAL DEBUGGING STEP: This means the file starts with non-log content
                                if (unmatchedLineCount < 5) {
                                    System.out.println("[WARNING] Skipping unmatched line (non-header): " + line);
                                } else if (unmatchedLineCount == 5) {
                                    System.out.println("[WARNING] (Suppressing further unmatched lines for brevity...)");
                                }
                                unmatchedLineCount++;
                            }
                        }

                        // Process the very last entry in the buffer before polling delay
                        printMatch(currentEntry, lowerCaseSearchTerm);

                        filePointer = fis.getChannel().position();
                        currentEntry = null; // Clear the buffer

                        System.out.println("[DEBUG] Finished reading chunk. Pointer moved to " + filePointer);

                    }

                } else if (fileLength < filePointer) {
                    System.out.println("[INFO] Log file truncated or rotated. Resetting pointer to start.");
                    filePointer = 0;
                    currentEntry = null;
                }

                Thread.sleep(1000); // Wait 1 second before checking again
            }
        } catch (IOException e) {
            System.err.println("\nError during file tailing: " + e.getMessage());
        } catch (InterruptedException e) {
            System.out.println("\nLog monitoring stopped by user. Total match checks performed: " + matchCheckCount);
            Thread.currentThread().interrupt();
        }
    }


    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);

        // --- 1. Define the log file path ---f
        // Using the path derived from previous context for the default
        final String defaultPath = "/Users/Thirani/Documents/APIM_HOME/wso2am-4.0.0/repository/logs/wso2carbon.log";
        String candidatePath = defaultPath;

        System.out.println("Current Default Log File Path: " + defaultPath);
        System.out.print("Enter a different path (or press Enter to use default): ");
        String userInputPath = scanner.nextLine();

        if (!userInputPath.trim().isEmpty()) {
            candidatePath = userInputPath.trim();
        }

        // --- Determine final file path ---
        File candidate = new File(candidatePath);
        final String logFilePath;

        if (candidate.isDirectory()) {
            logFilePath = new File(candidate, "wso2carbon.log").getAbsolutePath();
            System.out.println("Path resolved to (assuming wso2carbon.log): " + logFilePath);
        } else {
            logFilePath = candidatePath;
        }

        // --- 2. Get the search keyword from the user ---
        System.out.print("Enter the keyword or phrase to search for (e.g., 'ERROR', 'WARN', 'connect'): ");
        String searchTerm = scanner.nextLine().trim();

        if (searchTerm.isEmpty()) {
            System.out.println("Search term cannot be empty. Exiting.");
            scanner.close();
            return;
        }

        // --- 3. Determine Tailing Mode ---
        System.out.print("Do you want to scan the entire existing file first (Y/N)? : ");
        String modeChoice = scanner.nextLine().trim().toUpperCase();
        boolean startFromBeginning = modeChoice.equals("Y");

        scanner.close();

        // --- 4. Start live monitoring (Tailing) ---
        tailAndSearchLog(logFilePath, searchTerm, startFromBeginning);
    }
}