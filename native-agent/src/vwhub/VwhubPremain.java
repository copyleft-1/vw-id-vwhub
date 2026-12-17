package vwhub;

import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 本地 bench/虚拟机用的启动入口（-javaagent:/tmp/vwhub-agent.jar=/tmp/vwhub-agent.jar）。
 * 真车上由 deploy/boot.sh 通过 AttachLoader 调 VwhubAgent.agentmain。
 */
public final class VwhubPremain {
    private VwhubPremain() {}

    public static void premain(String args, Instrumentation inst) {
        final String jar = args == null || args.isEmpty() ? "/tmp/vwhub-agent.jar" : args;
        Thread t = new Thread(() -> {
            Path reply = Paths.get("/tmp/vwhub-reply.txt");
            for (int attempt = 1; attempt <= 240; attempt++) {
                try { Files.deleteIfExists(reply); } catch (Exception ignored) {}
                try {
                    VwhubAgent.agentmain("install\n" + reply + "\n" + jar);
                } catch (Throwable error) {
                    VwhubAgent.log("PREMAIN_SUBMIT_ERROR " + error);
                }
                for (int k = 0; k < 40 && !Files.exists(reply); k++) {
                    try { Thread.sleep(100); } catch (InterruptedException ie) { return; }
                }
                if (Files.exists(reply)) {
                    String result;
                    try {
                        result = new String(Files.readAllBytes(reply), StandardCharsets.UTF_8).trim();
                    } catch (Exception error) {
                        result = "";
                    }
                    VwhubAgent.log("PREMAIN_INSTALL_TRY " + attempt + " -> " + result);
                    if (result.startsWith("MENU_REGISTERED")) return;
                }
                try { Thread.sleep(1500); } catch (InterruptedException ie) { return; }
            }
            VwhubAgent.log("PREMAIN_GAVE_UP");
        }, "VwhubPremain");
        t.setDaemon(true);
        t.start();
    }
}