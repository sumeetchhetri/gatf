/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.db;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Δ199 test fixture: a tiny in-memory Redis ({@link #exec}) that a fake {@link RedisClient} calls directly and
 * {@link #serve()} exposes over RESP2 on a loopback port, so the real Jedis client can be driven without a server.
 * Strings, hashes, lists, sets and sorted sets; AUTH (with an ACL user), SELECT, CLIENT, PING, EXPIRE/TTL.
 */
public final class MiniRedis implements AutoCloseable {

    /** An error reply ({@code -ERR ...}). */
    public static final class Err extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public Err(String m) { super(m); }
    }

    /** Every command received, as sent (AUTH included, so a test can see the password went to the server). */
    public final List<List<String>> received = new CopyOnWriteArrayList<>();
    private final Map<String, Object> data = new HashMap<>();
    private final Map<String, Long> ttl = new HashMap<>();
    public String user = "default";
    public String password;
    private ServerSocket server;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();

    public synchronized Object exec(List<String> cmd) {
        received.add(Collections.unmodifiableList(new ArrayList<>(cmd)));
        String c = cmd.get(0).toUpperCase(Locale.ROOT);
        List<String> a = cmd.subList(1, cmd.size());
        switch (c) {
            case "AUTH": {
                String u = a.size() == 2 ? a.get(0) : "default";
                String p = a.get(a.size() - 1);
                if (password == null || !u.equals(user) || !p.equals(password)) {
                    throw new Err("WRONGPASS invalid username-password pair or user is disabled. user=" + u + " pass=" + p);
                }
                return "OK";
            }
            case "SELECT": case "CLIENT": return "OK";
            case "PING": return "PONG";
            case "GET": return bulk(str(a.get(0)));
            case "SET": data.put(a.get(0), a.get(1)); ttl.remove(a.get(0)); return "OK";
            case "DEL": { long n = 0; for (String k : a) { if (data.remove(k) != null) n++; ttl.remove(k); } return n; }
            case "EXISTS": { long n = 0; for (String k : a) if (data.containsKey(k)) n++; return n; }
            case "EXPIRE": if (!data.containsKey(a.get(0))) return 0L; ttl.put(a.get(0), Long.parseLong(a.get(1)) * 1000); return 1L;
            case "TTL": { long ms = !data.containsKey(a.get(0)) ? -2L : ttl.getOrDefault(a.get(0), -1L); return ms < 0 ? ms : ms / 1000; }
            // Δ219: TTLs are kept in ms and never count down (tests move GATF's clock instead)
            case "PEXPIRE": if (!data.containsKey(a.get(0))) return 0L; ttl.put(a.get(0), Long.parseLong(a.get(1))); return 1L;
            case "PTTL": return !data.containsKey(a.get(0)) ? -2L : ttl.getOrDefault(a.get(0), -1L);
            case "PERSIST": return data.containsKey(a.get(0)) && ttl.remove(a.get(0)) != null ? 1L : 0L;
            case "HSET": { Map<String, String> h = hash(a.get(0), true); long n = 0; for (int i = 1; i + 1 < a.size(); i += 2) if (h.put(a.get(i), a.get(i + 1)) == null) n++; return n; }
            case "HGET": { Map<String, String> h = hash(a.get(0), false); return bulk(h == null ? null : h.get(a.get(1))); }
            case "HGETALL": {
                Map<String, String> h = hash(a.get(0), false);
                List<Object> out = new ArrayList<>();
                if (h != null) for (Map.Entry<String, String> e : h.entrySet()) { out.add(bulk(e.getKey())); out.add(bulk(e.getValue())); }
                return out;
            }
            case "RPUSH": { List<String> l = list(a.get(0), true); l.addAll(a.subList(1, a.size())); return (long) l.size(); }
            case "LRANGE": {
                List<String> l = list(a.get(0), false);
                List<Object> out = new ArrayList<>();
                if (l != null) {
                    int s = idx(Integer.parseInt(a.get(1)), l.size());
                    int e = Math.min(idx(Integer.parseInt(a.get(2)), l.size()), l.size() - 1);
                    for (int i = s; i <= e; i++) out.add(bulk(l.get(i)));
                }
                return out;
            }
            case "SADD": { Set<String> s = set(a.get(0), true); long n = 0; for (String m : a.subList(1, a.size())) if (s.add(m)) n++; return n; }
            case "SMEMBERS": {
                Set<String> s = set(a.get(0), false);
                List<String> members = new ArrayList<>(s == null ? Set.of() : s);
                Collections.reverse(members);   // a real server returns members in no particular order
                List<Object> out = new ArrayList<>();
                for (String m : members) out.add(bulk(m));
                return out;
            }
            case "ZADD": { Map<String, Double> z = zset(a.get(0), true); long n = 0; for (int i = 1; i + 1 < a.size(); i += 2) if (z.put(a.get(i + 1), Double.parseDouble(a.get(i))) == null) n++; return n; }
            case "ZRANGE": {
                Map<String, Double> z = zset(a.get(0), false);
                boolean scores = a.stream().anyMatch(x -> x.equalsIgnoreCase("WITHSCORES"));
                List<Object> out = new ArrayList<>();
                if (z != null) {
                    List<Map.Entry<String, Double>> es = new ArrayList<>(z.entrySet());
                    es.sort(Map.Entry.comparingByValue());
                    int s = idx(Integer.parseInt(a.get(1)), es.size());
                    int e = Math.min(idx(Integer.parseInt(a.get(2)), es.size()), es.size() - 1);
                    for (int i = s; i <= e; i++) {
                        out.add(bulk(es.get(i).getKey()));
                        if (scores) out.add(bulk(fmt(es.get(i).getValue())));
                    }
                }
                return out;
            }
            // Δ213: the commands the Redis/Valkey fixture dialect sends
            case "TYPE": {
                Object v = data.get(a.get(0));
                return v == null ? "none" : v instanceof String ? "string" : v instanceof LinkedHashMap ? "hash"
                        : v instanceof ArrayList ? "list" : v instanceof TreeSet ? "set" : "zset";
            }
            case "HLEN": { Map<String, String> h = hash(a.get(0), false); return h == null ? 0L : (long) h.size(); }
            case "LLEN": { List<String> l = list(a.get(0), false); return l == null ? 0L : (long) l.size(); }
            case "SCARD": { Set<String> s = set(a.get(0), false); return s == null ? 0L : (long) s.size(); }
            case "ZCARD": { Map<String, Double> z = zset(a.get(0), false); return z == null ? 0L : (long) z.size(); }
            case "HDEL": { Map<String, String> h = hash(a.get(0), false); long n = 0; if (h != null) { for (String f : a.subList(1, a.size())) if (h.remove(f) != null) n++; if (h.isEmpty()) data.remove(a.get(0)); } return n; }
            case "SREM": { Set<String> s = set(a.get(0), false); long n = 0; if (s != null) { for (String m : a.subList(1, a.size())) if (s.remove(m)) n++; if (s.isEmpty()) data.remove(a.get(0)); } return n; }
            case "ZREM": { Map<String, Double> z = zset(a.get(0), false); long n = 0; if (z != null) { for (String m : a.subList(1, a.size())) if (z.remove(m) != null) n++; if (z.isEmpty()) data.remove(a.get(0)); } return n; }
            default: throw new Err("ERR unknown command '" + c + "'");
        }
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static int idx(int i, int n) {
        return i < 0 ? Math.max(0, n + i) : i;
    }

    private static byte[] bulk(String s) {
        return s == null ? null : s.getBytes(StandardCharsets.UTF_8);
    }

    private String str(String k) {
        Object v = data.get(k);
        if (v != null && !(v instanceof String)) throw new Err("WRONGTYPE Operation against a key holding the wrong kind of value");
        return (String) v;
    }

    @SuppressWarnings("unchecked")
    private <T> T typed(String k, Class<?> type, boolean create, T fresh) {
        Object v = data.get(k);
        if (v == null) {
            if (!create) return null;
            ttl.remove(k);   // Δ219: a key emptied by HDEL/SREM/ZREM lost its TTL with it
            data.put(k, fresh);
            return fresh;
        }
        if (!type.isInstance(v)) throw new Err("WRONGTYPE Operation against a key holding the wrong kind of value");
        return (T) v;
    }

    private Map<String, String> hash(String k, boolean create) { return typed(k, LinkedHashMap.class, create, new LinkedHashMap<String, String>()); }
    private List<String> list(String k, boolean create) { return typed(k, ArrayList.class, create, new ArrayList<String>()); }
    private Set<String> set(String k, boolean create) { return typed(k, TreeSet.class, create, new TreeSet<String>()); }
    private Map<String, Double> zset(String k, boolean create) { return typed(k, TreeMap.class, create, new TreeMap<String, Double>()); }

    /** Starts the RESP2 listener on a loopback port and returns the port. */
    public int serve() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    sockets.add(s);
                    Thread h = new Thread(() -> handle(s), "mini-redis-conn");
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    return;
                }
            }
        }, "mini-redis");
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    private void handle(Socket s) {
        try (Socket sock = s; InputStream in = new BufferedInputStream(sock.getInputStream()); OutputStream out = sock.getOutputStream()) {
            while (true) {
                List<String> cmd = readCommand(in);
                if (cmd == null) return;
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                try {
                    write(b, exec(cmd));
                } catch (Err e) {
                    b.reset();
                    b.write(('-' + e.getMessage() + "\r\n").getBytes(StandardCharsets.UTF_8));
                }
                out.write(b.toByteArray());
                out.flush();
            }
        } catch (IOException e) {
            // client went away
        }
    }

    private static List<String> readCommand(InputStream in) throws IOException {
        String head = line(in);
        if (head == null) return null;
        if (head.charAt(0) != '*') throw new IOException("inline commands unsupported");
        int n = Integer.parseInt(head.substring(1));
        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String len = line(in);
            int l = Integer.parseInt(len.substring(1));
            byte[] buf = in.readNBytes(l);
            in.readNBytes(2);
            out.add(new String(buf, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\r') { in.read(); return b.toString(StandardCharsets.UTF_8); }
            b.write(c);
        }
        return null;
    }

    private static void write(ByteArrayOutputStream b, Object r) throws IOException {
        if (r == null) b.write("$-1\r\n".getBytes(StandardCharsets.UTF_8));
        else if (r instanceof String) b.write(("+" + r + "\r\n").getBytes(StandardCharsets.UTF_8));
        else if (r instanceof Long) b.write((":" + r + "\r\n").getBytes(StandardCharsets.UTF_8));
        else if (r instanceof byte[]) {
            byte[] v = (byte[]) r;
            b.write(("$" + v.length + "\r\n").getBytes(StandardCharsets.UTF_8));
            b.write(v);
            b.write("\r\n".getBytes(StandardCharsets.UTF_8));
        } else if (r instanceof List) {
            List<?> l = (List<?>) r;
            b.write(("*" + l.size() + "\r\n").getBytes(StandardCharsets.UTF_8));
            for (Object x : l) write(b, x);
        } else {
            throw new IOException("unsupported reply " + r.getClass());
        }
    }

    /** A {@link RedisClient} that calls {@link #exec} directly (no socket). */
    public RedisClient client() {
        return new RedisClient() {
            @Override public Object call(String command, List<String> args) {
                List<String> cmd = new ArrayList<>();
                cmd.add(command);
                cmd.addAll(args);
                return exec(cmd);
            }

            @Override public void close() {
                // nothing to release
            }
        };
    }

    @Override
    public void close() throws IOException {
        if (server != null) server.close();
        for (Socket s : sockets) s.close();
    }
}
