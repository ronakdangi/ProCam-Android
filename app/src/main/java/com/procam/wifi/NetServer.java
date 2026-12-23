package com.procam.wifi;

import android.os.Build;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class NetServer {
    public static final int VIDEO_PORT = 9001;
    public static final int CONTROL_PORT = 9002;
    public static final int DISCOVERY_PORT = 9003;

    public interface CommandListener {
        void onCommand(JSONObject cmd);
        void onRequestKeyFrame();
        void onClientsChanged(int videoClients, int controlClients);
        JSONObject onGetCaps();
        JSONObject onGetState();
    }

    private static class VideoPacket {
        final byte[] data;
        final boolean isKeyOrConfig;

        VideoPacket(byte[] data, boolean isKeyOrConfig) {
            this.data = data;
            this.isKeyOrConfig = isKeyOrConfig;
        }
    }

    private final CommandListener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ServerSocket videoServerSocket;
    private ServerSocket controlServerSocket;
    private DatagramSocket discoverySocket;

    private final List<VideoClient> videoClients = new CopyOnWriteArrayList<>();
    private final List<ControlClient> controlClients = new CopyOnWriteArrayList<>();

    private volatile byte[] cachedCodecConfig = null;
    private volatile long bytesSentWindow = 0;

    public NetServer(CommandListener listener) {
        this.listener = listener;
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;

        new Thread(this::runVideoAcceptLoop, "VideoAccept").start();
        new Thread(this::runControlAcceptLoop, "ControlAccept").start();
        new Thread(this::runDiscoveryBeacon, "DiscoveryBeacon").start();
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) return;

        closeQuietly(videoServerSocket);
        closeQuietly(controlServerSocket);
        if (discoverySocket != null) {
            try { discoverySocket.close(); } catch (Exception ignored) {}
            discoverySocket = null;
        }

        for (VideoClient c : videoClients) c.close();
        videoClients.clear();
        for (ControlClient c : controlClients) c.close();
        controlClients.clear();
        notifyClientCount();
    }

    public boolean hasVideoClient() {
        return !videoClients.isEmpty();
    }

    public int getVideoClientCount() {
        return videoClients.size();
    }

    public int getControlClientCount() {
        return controlClients.size();
    }

    public long consumeBytesSent() {
        long b = bytesSentWindow;
        bytesSentWindow = 0;
        return b;
    }

    public void setCodecConfig(byte[] annexBConfig) {
        this.cachedCodecConfig = annexBConfig;
        broadcastVideo(annexBConfig, true);
    }

    public void broadcastVideo(byte[] data, boolean isKeyOrConfig) {
        if (data == null || data.length == 0 || videoClients.isEmpty()) return;
        VideoPacket pkt = new VideoPacket(data, isKeyOrConfig);
        for (VideoClient c : videoClients) {
            c.enqueue(pkt);
        }
    }

    public void broadcastJson(JSONObject obj) {
        if (obj == null || controlClients.isEmpty()) return;
        String line = obj.toString() + "\n";
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        for (ControlClient c : controlClients) {
            c.sendBytes(bytes);
        }
    }

    private void notifyClientCount() {
        listener.onClientsChanged(videoClients.size(), controlClients.size());
    }

    private void runVideoAcceptLoop() {
        try {
            videoServerSocket = new ServerSocket(VIDEO_PORT);
            videoServerSocket.setReuseAddress(true);
            while (running.get()) {
                Socket sock = videoServerSocket.accept();
                sock.setTcpNoDelay(true);
                try { sock.setSendBufferSize(512 * 1024); } catch (Exception ignored) {}
                VideoClient client = new VideoClient(sock);
                videoClients.add(client);
                byte[] cfg = cachedCodecConfig;
                if (cfg != null && cfg.length > 0) {
                    client.enqueue(new VideoPacket(cfg, true));
                }
                client.start();
                notifyClientCount();
                listener.onRequestKeyFrame();
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(videoServerSocket);
        }
    }

    private void runControlAcceptLoop() {
        try {
            controlServerSocket = new ServerSocket(CONTROL_PORT);
            controlServerSocket.setReuseAddress(true);
            while (running.get()) {
                Socket sock = controlServerSocket.accept();
                sock.setTcpNoDelay(true);
                ControlClient client = new ControlClient(sock);
                controlClients.add(client);
                client.start();
                notifyClientCount();

                // Push capabilities and state immediately
                JSONObject caps = listener.onGetCaps();
                JSONObject st = listener.onGetState();
                if (caps != null) client.sendBytes((caps.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                if (st != null) client.sendBytes((st.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(controlServerSocket);
        }
    }

    private void runDiscoveryBeacon() {
        try {
            discoverySocket = new DatagramSocket();
            discoverySocket.setBroadcast(true);
            String model = Build.MODEL != null ? Build.MODEL.replace("|", " ") : "Android";
            byte[] payload = ("PROCAM|" + VIDEO_PORT + "|" + CONTROL_PORT + "|" + model)
                    .getBytes(StandardCharsets.UTF_8);
            InetAddress broadcast = InetAddress.getByName("255.255.255.255");
            while (running.get()) {
                try {
                    DatagramPacket packet = new DatagramPacket(payload, payload.length, broadcast, DISCOVERY_PORT);
                    discoverySocket.send(packet);
                } catch (Exception ignored) {
                }
                try { Thread.sleep(2000); } catch (InterruptedException ignored) { break; }
            }
        } catch (Exception ignored) {
        }
    }

    private class VideoClient {
        private final Socket socket;
        private final LinkedBlockingQueue<VideoPacket> queue = new LinkedBlockingQueue<>(90);
        private final AtomicBoolean active = new AtomicBoolean(true);

        VideoClient(Socket socket) {
            this.socket = socket;
        }

        void start() {
            new Thread(this::writeLoop, "VideoWriter").start();
        }

        void enqueue(VideoPacket pkt) {
            if (!active.get()) return;
            if (!queue.offer(pkt)) {
                // Queue full: drop stale non-keyframe packets to keep latency low
                if (pkt.isKeyOrConfig) {
                    queue.clear();
                    byte[] cfg = cachedCodecConfig;
                    if (cfg != null && cfg != pkt.data) {
                        queue.offer(new VideoPacket(cfg, true));
                    }
                    queue.offer(pkt);
                } else {
                    queue.poll();
                    queue.offer(pkt);
                }
            }
        }

        private void writeLoop() {
            try {
                OutputStream out = socket.getOutputStream();
                while (active.get() && running.get()) {
                    VideoPacket pkt = queue.poll(500, TimeUnit.MILLISECONDS);
                    if (pkt == null) continue;
                    out.write(pkt.data);
                    out.flush();
                    bytesSentWindow += pkt.data.length;
                }
            } catch (Exception ignored) {
            } finally {
                close();
                videoClients.remove(this);
                notifyClientCount();
            }
        }

        void close() {
            if (active.compareAndSet(true, false)) {
                closeQuietly(socket);
                queue.clear();
            }
        }
    }

    private class ControlClient {
        private final Socket socket;
        private final LinkedBlockingQueue<byte[]> outQueue = new LinkedBlockingQueue<>(64);
        private final AtomicBoolean active = new AtomicBoolean(true);

        ControlClient(Socket socket) {
            this.socket = socket;
        }

        void start() {
            new Thread(this::writeLoop, "ControlWriter").start();
            new Thread(this::readLoop, "ControlReader").start();
        }

        void sendBytes(byte[] data) {
            if (!active.get()) return;
            if (!outQueue.offer(data)) {
                outQueue.poll();
                outQueue.offer(data);
            }
        }

        private void writeLoop() {
            try {
                OutputStream out = socket.getOutputStream();
                while (active.get() && running.get()) {
                    byte[] data = outQueue.poll(500, TimeUnit.MILLISECONDS);
                    if (data == null) continue;
                    out.write(data);
                    out.flush();
                }
            } catch (Exception ignored) {
            } finally {
                close();
                controlClients.remove(this);
                notifyClientCount();
            }
        }

        private void readLoop() {
            try {
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)
                );
                String line;
                while (active.get() && running.get() && (line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    try {
                        JSONObject cmd = new JSONObject(line);
                        listener.onCommand(cmd);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            } finally {
                close();
                controlClients.remove(this);
                notifyClientCount();
            }
        }

        void close() {
            if (active.compareAndSet(true, false)) {
                closeQuietly(socket);
                outQueue.clear();
            }
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try { c.close(); } catch (Exception ignored) {}
        }
    }

    public static String getLocalIpv4Address() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return "Not on Wi-Fi";
            for (NetworkInterface nif : Collections.list(interfaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName() != null ? nif.getName().toLowerCase(java.util.Locale.US) : "";
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                for (InetAddress addr : Collections.list(addrs)) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (name.contains("wlan") || name.contains("ap")) {
                            return ip;
                        }
                        if (addr.isSiteLocalAddress() && fallback == null) {
                            fallback = ip;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback != null ? fallback : "Not on Wi-Fi";
    }
}
