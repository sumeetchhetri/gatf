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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Δ199: a Redis command line ({@code HGET user:1 status}) as an argument list, pure.
 *
 * <p>Arguments split on whitespace; {@code "double quotes"} (with {@code \"}, {@code \\}, {@code \n}, {@code \t}
 * escapes) and {@code 'single quotes'} (literal) keep spaces. An <b>unquoted</b> argument that is exactly {@code ?}
 * takes the next positional value and one that is exactly {@code :name} the named value; each value becomes one
 * argument as is, so it can never add an argument or a command. A quoted {@code ":name"} is text.
 *
 * <p>{@link #READ} lists the commands {@code query} (assertions, providers) may run; {@link #WRITE} the extra ones
 * a fixture or hook may run on a data source with {@code allowWrites=true}. Server, script and multi-key scan
 * commands ({@code FLUSHALL}, {@code CONFIG}, {@code EVAL}, {@code KEYS}, ...) are refused everywhere.
 */
public final class RedisCommand {

    public static final Set<String> READ = Set.of(
            "GET", "MGET", "STRLEN", "GETRANGE", "EXISTS", "TYPE", "TTL", "PTTL",
            "HGET", "HMGET", "HGETALL", "HKEYS", "HVALS", "HLEN", "HEXISTS", "HSTRLEN",
            "LRANGE", "LLEN", "LINDEX", "LPOS",
            "SMEMBERS", "SISMEMBER", "SMISMEMBER", "SCARD",
            "ZRANGE", "ZREVRANGE", "ZRANGEBYSCORE", "ZREVRANGEBYSCORE", "ZSCORE", "ZMSCORE", "ZCARD", "ZCOUNT", "ZRANK", "ZREVRANK");

    public static final Set<String> WRITE = Set.of(
            "SET", "SETEX", "PSETEX", "SETNX", "MSET", "APPEND", "INCR", "INCRBY", "INCRBYFLOAT", "DECR", "DECRBY",
            "DEL", "UNLINK", "EXPIRE", "PEXPIRE", "EXPIREAT", "PEXPIREAT", "PERSIST",
            "HSET", "HSETNX", "HMSET", "HDEL", "HINCRBY", "HINCRBYFLOAT",
            "LPUSH", "RPUSH", "LPOP", "RPOP", "LREM", "LSET", "LTRIM",
            "SADD", "SREM", "ZADD", "ZREM", "ZINCRBY");

    private static final Pattern NAMED = Pattern.compile(":([A-Za-z_][A-Za-z0-9_]*)");

    /** The command name (upper case) and its arguments. */
    public final String name;
    public final List<String> args;

    private RedisCommand(String name, List<String> args) {
        this.name = name;
        this.args = Collections.unmodifiableList(args);
    }

    /** Parses and binds {@code text}; see the class comment. */
    public static RedisCommand parse(String text, List<Object> positional, Function<String, Optional<Object>> named, boolean strict) {
        List<String> out = new ArrayList<>();
        int nextPos = 0;
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            StringBuilder tok = new StringBuilder();
            boolean quoted = false;
            while (i < n && !Character.isWhitespace(text.charAt(i))) {
                char d = text.charAt(i);
                if (d == '"') {
                    quoted = true;
                    i++;
                    boolean closed = false;
                    while (i < n) {
                        char e = text.charAt(i);
                        if (e == '\\' && i + 1 < n) {
                            char f = text.charAt(i + 1);
                            tok.append(f == 'n' ? '\n' : f == 't' ? '\t' : f == 'r' ? '\r' : f);
                            i += 2;
                            continue;
                        }
                        if (e == '"') { closed = true; i++; break; }
                        tok.append(e);
                        i++;
                    }
                    if (!closed) throw new DbException("Unterminated \" in the Redis command");
                } else if (d == '\'') {
                    quoted = true;
                    int end = text.indexOf('\'', i + 1);
                    if (end < 0) throw new DbException("Unterminated ' in the Redis command");
                    tok.append(text, i + 1, end);
                    i = end + 1;
                } else {
                    tok.append(d);
                    i++;
                }
            }
            String t = tok.toString();
            boolean marker = !quoted && (t.equals("?") && positional != null || NAMED.matcher(t).matches());
            if (marker && out.isEmpty()) throw new DbException("Bad Redis command name: the command can't be a bind marker");
            if (!quoted && t.equals("?") && positional != null) {
                if (nextPos >= positional.size()) {
                    throw new DbException("Command has more ? markers than the " + positional.size() + " values bound");
                }
                out.add(value(positional.get(nextPos++)));
            } else if (!quoted && NAMED.matcher(t).matches()) {
                Optional<Object> v = named == null ? Optional.empty() : named.apply(t.substring(1));
                if (v != null && v.isPresent()) {
                    out.add(value(v.get()));
                } else {
                    if (strict) throw new DbException("No value bound for " + t);
                    out.add(t);
                }
            } else {
                out.add(t);
            }
        }
        if (positional != null && nextPos != positional.size()) {
            throw new DbException("Command has " + nextPos + " ? markers but " + positional.size() + " values were bound");
        }
        if (out.isEmpty()) throw new DbException("query cannot be empty");
        String name = out.remove(0).toUpperCase(Locale.ROOT);
        if (!name.matches("[A-Z][A-Z0-9_.|-]*")) throw new DbException("Bad Redis command name");
        return new RedisCommand(name, out);
    }

    private static String value(Object v) {
        if (v == null || v == DbValues.NULL) throw new DbException("A Redis argument can't be null");
        return DbValues.asString(v);
    }

    public boolean isRead() {
        return READ.contains(name);
    }

    public boolean isWrite() {
        return WRITE.contains(name);
    }

    /** Text for logs and errors: the command and the argument count; arguments (bound values) never show. */
    @Override
    public String toString() {
        return name + " [" + args.size() + " args]";
    }
}
