package org.openphc.cce.admin.e2e.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stops and starts the real local gateway, for the scenario where the gateway is down. Stops it by its port (the
 * process listening on :8095), never by name; starts it with local/start-gateway.sh, the same command a person uses.
 */
public final class LocalGateway {

	private static final int PORT = 8095;
	private static final int STOP_WAIT_SECONDS = 30;

	// ss prints "… users:(("java",pid=1234,fd=5))"; keep 1234
	private static final Pattern PID = Pattern.compile("pid=(\\d+)");

	private LocalGateway() {
	}

	/** Stops whatever listens on :8095 and waits until the port is free. Nothing listening: nothing to do. */
	public static void stop() {
		Long pid = pidOnPort();
		if (pid == null) {
			return;
		}
		Optional<ProcessHandle> process = ProcessHandle.of(pid);
		if (process.isPresent()) {
			process.get().destroy();
		}
		for (int second = 0; second < STOP_WAIT_SECONDS; second++) {
			if (pidOnPort() == null) {
				return;
			}
			sleepOneSecond();
		}
		throw new IllegalStateException("Gateway (pid " + pid + ") is still on :" + PORT + " after "
				+ STOP_WAIT_SECONDS + "s");
	}

	/** Starts it with local/start-gateway.sh, which returns once the gateway answers (or fails with a reason). */
	public static void start() {
		ProcessBuilder builder = new ProcessBuilder("./local/start-gateway.sh").redirectErrorStream(true);
		try {
			Process script = builder.start();
			String output = new String(script.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			int exitCode = script.waitFor();
			if (exitCode != 0) {
				throw new IllegalStateException("start-gateway.sh failed (exit " + exitCode + "):\n" + output);
			}
		} catch (IOException e) {
			throw new IllegalStateException("Could not run ./local/start-gateway.sh", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while starting the gateway", e);
		}
	}

	/** True when something answers on :8095. */
	public static boolean isUp() {
		return pidOnPort() != null;
	}

	/** The pid listening on :8095, or null. */
	private static Long pidOnPort() {
		String listening = run("ss", "-ltnpH", "sport = :" + PORT);
		Matcher pid = PID.matcher(listening);
		if (!pid.find()) {
			return null;
		}
		return Long.valueOf(pid.group(1));
	}

	private static String run(String... command) {
		try {
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			process.waitFor();
			return output;
		} catch (IOException e) {
			throw new IllegalStateException("Could not run " + String.join(" ", command), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while running " + String.join(" ", command), e);
		}
	}

	private static void sleepOneSecond() {
		try {
			Thread.sleep(1000);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while waiting for the gateway to stop", e);
		}
	}
}
