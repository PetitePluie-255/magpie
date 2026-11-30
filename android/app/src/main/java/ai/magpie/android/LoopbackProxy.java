package ai.magpie.android;

import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Lets the unmodified netgo core use Android's DNS, including VPN/private DNS.
 * HTTPS is a byte tunnel: certificates and TLS stay between Go and the provider.
 */
final class LoopbackProxy implements Closeable {
    private final ServerSocket listener;
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final Semaphore capacity = new Semaphore(64);
    private final String credential;
    private volatile boolean closed;

    LoopbackProxy(String secret) throws IOException {
        credential = "Basic " + Base64.encodeToString(("magpie:"+secret).getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP);
        listener = new ServerSocket(0,16,InetAddress.getByName("127.0.0.1"));
        threads.execute(() -> {
            while (!closed) {
                try {
                    Socket client = listener.accept();
                    if (!capacity.tryAcquire()) { client.close(); continue; }
                    sockets.add(client);
                    threads.execute(() -> handle(client));
                } catch (IOException | RejectedExecutionException e) { if (!closed) close(); }
            }
        });
    }

    String address(String secret) { return "http://magpie:"+secret+"@127.0.0.1:"+listener.getLocalPort(); }

    private void handle(Socket client) {
        Socket remote = null;
        try {
            client.setSoTimeout(15000);
            InputStream input = client.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            int tail = 0;
            while (bytes.size() < 32768) {
                int b = input.read(); if (b == -1) return;
                bytes.write(b); tail = (tail << 8) | b;
                if (tail == 0x0d0a0d0a) break;
            }
            if (tail != 0x0d0a0d0a) return;
            String[] lines = bytes.toString(StandardCharsets.ISO_8859_1.name()).split("\r\n");
            String[] first = lines[0].split(" ",3);
            if (first.length != 3) return;
            String auth = "";
            for (int i=1;i<lines.length;i++) if (lines[i].toLowerCase(Locale.ROOT).startsWith("proxy-authorization:")) auth=lines[i].substring(lines[i].indexOf(':')+1).trim();
            if (!MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),credential.getBytes(StandardCharsets.UTF_8))) {
                client.getOutputStream().write("HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"Magpie\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)); return;
            }
            boolean tunnel = first[0].equals("CONNECT");
            URI uri = new URI(tunnel ? "https://"+first[1] : first[1]);
            String host=uri.getHost(); int port=uri.getPort();
            if (port == -1) port=tunnel ? 443 : 80;
            if (host == null || port<1 || port>65535 || (!tunnel && !"http".equals(uri.getScheme()))) return;
            remote = new Socket(); sockets.add(remote);
            remote.connect(new InetSocketAddress(host,port),15000);
            remote.setTcpNoDelay(true); client.setTcpNoDelay(true); client.setSoTimeout(0);
            if (tunnel) client.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            else {
                String path=uri.getRawPath(); if (path==null || path.isEmpty()) path="/";
                if (uri.getRawQuery()!=null) path+="?"+uri.getRawQuery();
                StringBuilder header=new StringBuilder(first[0]+" "+path+" "+first[2]+"\r\n");
                for (int i=1;i<lines.length;i++) {
                    String lower=lines[i].toLowerCase(Locale.ROOT);
                    if (!lower.startsWith("proxy-") && !lower.startsWith("connection:")) header.append(lines[i]).append("\r\n");
                }
                header.append("Connection: close\r\n\r\n");
                remote.getOutputStream().write(header.toString().getBytes(StandardCharsets.ISO_8859_1));
            }
            Socket upstream=remote;
            threads.execute(() -> { try { pump(client.getInputStream(),upstream.getOutputStream()); upstream.shutdownOutput(); } catch (IOException ignored) { } });
            pump(remote.getInputStream(),client.getOutputStream());
        } catch (Exception e) {
            try { client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)); } catch (IOException ignored) { }
        } finally {
            closeSocket(client); if (remote != null) closeSocket(remote); capacity.release();
        }
    }

    private static void pump(InputStream source,OutputStream destination) throws IOException {
        byte[] buffer=new byte[32768]; int n;
        while ((n=source.read(buffer))!=-1) { destination.write(buffer,0,n); destination.flush(); }
    }
    private void closeSocket(Socket socket) { sockets.remove(socket); try { socket.close(); } catch (IOException ignored) { } }
    @Override public void close() {
        closed=true;
        try { listener.close(); } catch (IOException ignored) { }
        for (Socket s:sockets) closeSocket(s);
        threads.shutdownNow();
    }
}
