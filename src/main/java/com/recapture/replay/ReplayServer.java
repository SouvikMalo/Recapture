package com.recapture.replay;

import com.recapture.storage.PacketLog;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A one-connection server on 127.0.0.1 that speaks just enough of the protocol to feed a
 * recorded session back to the game. No compression, no encryption. No Minecraft classes.
 */
public final class ReplayServer implements AutoCloseable {
	private static final int FINISH_CONFIGURATION_ACK = 3;
	private static final long FALLBACK_SNAPSHOT_MICROS = 1_500_000;

	private final ServerSocket server;
	private final Path recording;
	private final byte[] loginFinished;
	private final List<byte[]> afterSnapshot;
	private final List<byte[]> periodic;
	private final LinkedBlockingQueue<Integer> received = new LinkedBlockingQueue<>();
	private volatile boolean configured;
	private volatile boolean closed;
	private volatile long clock;
	private volatile Socket socket;

	/**
	 * @param afterSnapshot sent once after the starting world
	 * @param periodic      sent every 5 seconds (keep-alive and the like)
	 */
	public ReplayServer(Path recording, byte[] loginFinished, List<byte[]> afterSnapshot, List<byte[]> periodic)
			throws IOException {
		this.recording = recording;
		this.loginFinished = loginFinished;
		this.afterSnapshot = afterSnapshot;
		this.periodic = periodic;
		this.server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
		this.server.setSoTimeout(30_000);
		thread("ReCapture-Replay", this::serve);
	}

	public int port() {
		return server.getLocalPort();
	}

	/** Recorded packets up to this time are sent. */
	public void setClock(long micros) {
		clock = micros;
	}

	private static void thread(String name, Runnable task) {
		Thread thread = new Thread(task, name);
		thread.setDaemon(true);
		thread.start();
	}

	private void serve() {
		try (ServerSocket listening = server; Socket client = listening.accept();
				PacketLog.Cursor log = PacketLog.open(recording)) {
			socket = client;
			if (closed) {
				return;
			}
			client.setTcpNoDelay(true);
			thread("ReCapture-Replay-Read", () -> drain(client));
			OutputStream out = new BufferedOutputStream(client.getOutputStream(), 1 << 16);

			await(); // handshake
			await(); // login hello
			send(out, loginFinished);
			out.flush();
			await(); // login acknowledged

			boolean playing = false, snapshotDone = false;
			long lastPeriodic = System.nanoTime();
			PacketLog.Entry entry = nextForGame(log);
			while (!closed) {
				boolean due = entry != null && (!snapshotDone || entry.micros() <= clock);
				if (due) {
					if (entry.kind() == PacketLog.CONFIGURATION) {
						if (playing) {
							entry = null; // the server changed: playback of this world ends here
							continue;
						}
						send(out, entry.data());
					} else {
						if (!playing) {
							out.flush();
							while (await() != FINISH_CONFIGURATION_ACK) {
								// client settings, known packs and so on
							}
							configured = true;
							playing = true;
						}
						// Recordings from 0.4.0 have no end-of-snapshot marker.
						if (!snapshotDone && (entry.kind() == PacketLog.SNAPSHOT_END
								|| entry.micros() > FALLBACK_SNAPSHOT_MICROS)) {
							snapshotDone = true;
							for (byte[] packet : afterSnapshot) {
								send(out, packet);
							}
						}
						if (entry.kind() != PacketLog.SNAPSHOT_END) {
							send(out, entry.data());
						}
					}
					entry = nextForGame(log);
				} else {
					if (entry == null && playing && !snapshotDone) {
						snapshotDone = true; // very short recording without a marker
						for (byte[] packet : afterSnapshot) {
							send(out, packet);
						}
					}
					if (playing && System.nanoTime() - lastPeriodic > 5_000_000_000L) {
						for (byte[] packet : periodic) {
							send(out, packet);
						}
						lastPeriodic = System.nanoTime();
					}
					out.flush();
					Thread.sleep(10);
				}
			}
		} catch (IOException | InterruptedException e) {
			if (!closed) {
				System.getLogger("ReCapture").log(System.Logger.Level.WARNING, "Replay server stopped", e);
			}
		}
	}

	private static PacketLog.Entry nextForGame(PacketLog.Cursor log) throws IOException {
		PacketLog.Entry entry = log.next();
		while (entry != null && entry.kind() == PacketLog.LOCAL) {
			entry = log.next();
		}
		return entry;
	}

	private int await() throws InterruptedException, IOException {
		Integer id = received.poll(30, TimeUnit.SECONDS);
		if (id == null || id < 0) {
			throw new IOException("The game stopped responding during replay setup");
		}
		return id;
	}

	/** Reads and discards what the game sends, remembering packet ids only during setup. */
	private void drain(Socket client) {
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(client.getInputStream()))) {
			while (!closed) {
				int length = readVarInt(in);
				int id = length > 0 ? in.readUnsignedByte() : 0;
				in.skipNBytes(Math.max(0, length - 1));
				if (!configured) {
					received.add(id);
				}
			}
		} catch (IOException e) {
			received.add(-1);
		}
	}

	private static int readVarInt(DataInputStream in) throws IOException {
		int value = 0;
		for (int shift = 0; shift < 35; shift += 7) {
			int b = in.readUnsignedByte();
			value |= (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return value;
			}
		}
		throw new IOException("Bad packet length");
	}

	private static void send(OutputStream out, byte[] packet) throws IOException {
		int length = packet.length;
		while ((length & ~0x7F) != 0) {
			out.write((length & 0x7F) | 0x80);
			length >>>= 7;
		}
		out.write(length);
		out.write(packet);
	}

	@Override
	public void close() {
		closed = true;
		try {
			server.close();
			Socket current = socket;
			if (current != null) {
				current.close();
			}
		} catch (IOException e) {
			// already closed
		}
	}
}
