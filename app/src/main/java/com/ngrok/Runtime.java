package com.ngrok;

/** Android loader for the ngrok Java SDK's native session. */
final class Runtime {
    private static final Logger LOGGER = new Logger();

    private Runtime() {}

    public static void load() {
        System.loadLibrary("ngrok_java");
    }

    public static Logger getLogger() {
        return LOGGER;
    }

    static native void init(Logger logger);

    static final class Logger {
        public String getLevel() {
            return "ERROR";
        }

        public void log(String level, String target, String message) {
            // Native messages can include session details. The UI reports stable error states.
        }
    }
}
