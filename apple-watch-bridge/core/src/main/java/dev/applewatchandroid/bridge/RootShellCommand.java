package dev.applewatchandroid.bridge;

import java.util.List;

/** Builds Magisk su argv, keeping the shell command as one argument. */
public final class RootShellCommand {
    private RootShellCommand() {
    }

    public static List<String> arguments(String shellCommand) {
        return List.of("su", "0", "-c", shellCommand);
    }
}
