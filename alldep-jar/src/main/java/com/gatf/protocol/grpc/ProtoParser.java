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
package com.gatf.protocol.grpc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.protobuf.DescriptorProtos.DescriptorProto;
import com.google.protobuf.DescriptorProtos.EnumDescriptorProto;
import com.google.protobuf.DescriptorProtos.EnumValueDescriptorProto;
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.MessageOptions;
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto;
import com.google.protobuf.DescriptorProtos.OneofDescriptorProto;
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto;

/**
 * Δ165: parses {@code .proto} source (proto2 / proto3) into a {@link FileDescriptorProto}, so a test can describe a
 * service without {@code protoc}. Covers what a call needs: package, imports, messages (nested), enums, fields with
 * labels, {@code map<,>}, {@code oneof}, proto3 {@code optional}, {@code json_name} / {@code default} / {@code packed}
 * field options, and services with unary and streaming rpcs. Other options and {@code extend} blocks are read and
 * skipped. Groups and editions are rejected with a message pointing at the descriptor-set route.
 * Type names are left as written; {@code Descriptors.FileDescriptor.buildFrom} resolves them by protobuf's scoping rules.
 */
public final class ProtoParser {

    /** A parse error with the file name and line. */
    public static final class ProtoParseException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        ProtoParseException(String msg) { super(msg); }
    }

    private static final Map<String, FieldDescriptorProto.Type> SCALARS = new HashMap<>();
    static {
        SCALARS.put("double", FieldDescriptorProto.Type.TYPE_DOUBLE);
        SCALARS.put("float", FieldDescriptorProto.Type.TYPE_FLOAT);
        SCALARS.put("int64", FieldDescriptorProto.Type.TYPE_INT64);
        SCALARS.put("uint64", FieldDescriptorProto.Type.TYPE_UINT64);
        SCALARS.put("int32", FieldDescriptorProto.Type.TYPE_INT32);
        SCALARS.put("fixed64", FieldDescriptorProto.Type.TYPE_FIXED64);
        SCALARS.put("fixed32", FieldDescriptorProto.Type.TYPE_FIXED32);
        SCALARS.put("bool", FieldDescriptorProto.Type.TYPE_BOOL);
        SCALARS.put("string", FieldDescriptorProto.Type.TYPE_STRING);
        SCALARS.put("bytes", FieldDescriptorProto.Type.TYPE_BYTES);
        SCALARS.put("uint32", FieldDescriptorProto.Type.TYPE_UINT32);
        SCALARS.put("sfixed32", FieldDescriptorProto.Type.TYPE_SFIXED32);
        SCALARS.put("sfixed64", FieldDescriptorProto.Type.TYPE_SFIXED64);
        SCALARS.put("sint32", FieldDescriptorProto.Type.TYPE_SINT32);
        SCALARS.put("sint64", FieldDescriptorProto.Type.TYPE_SINT64);
    }

    private final String fileName;
    private final List<Tok> toks;
    private int pos;
    private boolean proto3;
    private String pkg = "";

    private ProtoParser(String fileName, String src) {
        this.fileName = fileName;
        this.toks = tokenize(fileName, src);
    }

    /** Parses one file. {@code fileName} is the import path other files use for it (e.g. {@code shop/v1/cart.proto}). */
    public static FileDescriptorProto parse(String fileName, String source) {
        return new ProtoParser(fileName, source).file();
    }

    // ------------------------------------------------------------------ grammar

    private FileDescriptorProto file() {
        FileDescriptorProto.Builder f = FileDescriptorProto.newBuilder().setName(fileName);
        boolean first = true;
        while (!atEnd()) {
            Tok t = peek();
            if (t.is(";")) { next(); continue; }
            String kw = t.text;
            if (first && kw.equals("syntax")) {
                next(); expect("="); String s = string(); expect(";");
                if (s.equals("proto3")) proto3 = true;
                else if (!s.equals("proto2")) throw err(t, "unsupported syntax \"" + s + "\"");
                if (proto3) f.setSyntax("proto3");
            } else if (kw.equals("edition")) {
                throw err(t, "protobuf editions are not supported by the built-in parser; use grpc.descriptorSet (protoc --include_imports --descriptor_set_out)");
            } else if (kw.equals("package")) {
                next(); pkg = fullIdent(); expect(";"); f.setPackage(pkg);
            } else if (kw.equals("import")) {
                next();
                boolean pub = false, weak = false;
                if (peek().is("public")) { next(); pub = true; } else if (peek().is("weak")) { next(); weak = true; }
                String path = string(); expect(";");
                if (pub) f.addPublicDependency(f.getDependencyCount());
                if (weak) f.addWeakDependency(f.getDependencyCount());
                f.addDependency(path);
            } else if (kw.equals("option")) {
                next(); skipOptionStatement();
            } else if (kw.equals("message")) {
                next(); f.addMessageType(message(prefix(pkg)));
            } else if (kw.equals("enum")) {
                next(); f.addEnumType(enumDef());
            } else if (kw.equals("service")) {
                next(); f.addService(service());
            } else if (kw.equals("extend")) {
                next(); fullIdent(); skipBlock();
            } else {
                throw err(t, "unexpected '" + t.text + "'");
            }
            first = false;
        }
        return f.build();
    }

    private static String prefix(String scope) { return scope.isEmpty() ? "" : scope + "."; }

    private DescriptorProto message(String scopePrefix) {
        Tok nameTok = peek();
        String name = ident();
        String full = scopePrefix + name;
        DescriptorProto.Builder m = DescriptorProto.newBuilder().setName(name);
        expect("{");
        while (!peek().is("}")) {
            Tok t = peek();
            switch (t.text) {
                case ";": next(); break;
                case "message": next(); m.addNestedType(message(full + ".")); break;
                case "enum": next(); m.addEnumType(enumDef()); break;
                case "option": next(); skipOptionStatement(); break;
                case "reserved": next(); skipStatement(); break;
                case "extensions": next(); skipStatement(); break;
                case "extend": next(); fullIdent(); skipBlock(); break;
                case "oneof": next(); oneof(m, full); break;
                case "map": if (peek(1).is("<")) { mapField(m, full, -1); break; } // else a field whose type is named map
                default: field(m, full, -1, true); break;
            }
            if (atEnd()) throw err(nameTok, "message " + name + " is not closed");
        }
        next();
        // protoc's rule, applied once the whole message is known: the synthetic oneof of a proto3 optional field is
        // the field name with a leading "_" (unless it has one), then "X" prepended until no field or oneof has it.
        // Synthetic oneofs come after the real ones.
        java.util.Set<String> names = new java.util.HashSet<>();
        for (FieldDescriptorProto f : m.getFieldList()) names.add(f.getName());
        for (OneofDescriptorProto o : m.getOneofDeclList()) names.add(o.getName());
        for (int i = 0; i < m.getFieldCount(); i++) {
            if (!m.getField(i).getProto3Optional()) continue;
            String n = m.getField(i).getName();
            if (!n.startsWith("_")) n = "_" + n;
            while (names.contains(n)) n = "X" + n;
            names.add(n);
            m.addOneofDecl(OneofDescriptorProto.newBuilder().setName(n));
            m.setField(i, m.getField(i).toBuilder().setOneofIndex(m.getOneofDeclCount() - 1));
        }
        return m.build();
    }

    private void oneof(DescriptorProto.Builder m, String full) {
        String name = ident();
        int index = m.getOneofDeclCount();
        m.addOneofDecl(OneofDescriptorProto.newBuilder().setName(name));
        expect("{");
        while (!peek().is("}")) {
            Tok t = peek();
            if (t.is(";")) { next(); continue; }
            if (t.is("option")) { next(); skipOptionStatement(); continue; }
            if (t.is("map") && peek(1).is("<")) throw err(t, "map fields are not allowed in a oneof");
            field(m, full, index, false);
        }
        next();
    }

    private void field(DescriptorProto.Builder m, String full, int oneofIndex, boolean optionalAllowed) {
        Tok start = peek();
        FieldDescriptorProto.Label label = FieldDescriptorProto.Label.LABEL_OPTIONAL;
        boolean explicitOptional = false;
        if (oneofIndex < 0) {
            if (peek().is("repeated")) { next(); label = FieldDescriptorProto.Label.LABEL_REPEATED; }
            else if (peek().is("required")) { next(); label = FieldDescriptorProto.Label.LABEL_REQUIRED; }
            else if (peek().is("optional")) { next(); explicitOptional = true; }
        }
        if (peek().is("group")) throw err(peek(), "groups are not supported by the built-in parser; use grpc.descriptorSet");
        String type = typeName();
        String name = ident();
        expect("=");
        int number = fieldNumber();
        FieldDescriptorProto.Builder f = FieldDescriptorProto.newBuilder().setName(name).setNumber(number).setLabel(label);
        setType(f, type);
        if (oneofIndex >= 0) f.setOneofIndex(oneofIndex);
        if (proto3 && explicitOptional) {
            f.setProto3Optional(true);
            if (!optionalAllowed) throw err(start, "optional is not allowed here");
        }
        if (peek().is("[")) fieldOptions(f);
        expect(";");
        m.addField(f);
    }

    /** A field number: 1 to 2^29-1, as protoc requires (the 19000-19999 reserved range is left to buildFrom). */
    private int fieldNumber() {
        Tok t = peek();
        long n = intLit();
        if (n < 1 || n > 536_870_911L) throw err(t, "field number out of range (1 to 536870911): " + n);
        return (int) n;
    }

    /** Map keys may be any integral or string scalar, as protoc requires. */
    private static final java.util.Set<String> MAP_KEYS = new java.util.HashSet<>(java.util.Arrays.asList(
            "int32", "int64", "uint32", "uint64", "sint32", "sint64", "fixed32", "fixed64", "sfixed32", "sfixed64", "bool", "string"));

    private void mapField(DescriptorProto.Builder m, String full, int unused) {
        next(); // map
        expect("<");
        Tok keyTok = peek();
        String keyType = typeName();
        if (!MAP_KEYS.contains(keyType)) throw err(keyTok, "invalid map key type " + keyType + " (integral, bool or string only)");
        expect(",");
        String valueType = typeName();
        expect(">");
        String name = ident();
        expect("=");
        int number = fieldNumber();
        String entryName = camel(name) + "Entry";
        DescriptorProto.Builder entry = DescriptorProto.newBuilder().setName(entryName)
                .setOptions(MessageOptions.newBuilder().setMapEntry(true));
        FieldDescriptorProto.Builder k = FieldDescriptorProto.newBuilder().setName("key").setNumber(1)
                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL).setJsonName("key");
        setType(k, keyType);
        FieldDescriptorProto.Builder v = FieldDescriptorProto.newBuilder().setName("value").setNumber(2)
                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL).setJsonName("value");
        setType(v, valueType);
        entry.addField(k).addField(v);
        m.addNestedType(entry);
        FieldDescriptorProto.Builder f = FieldDescriptorProto.newBuilder().setName(name).setNumber(number)
                .setLabel(FieldDescriptorProto.Label.LABEL_REPEATED)
                .setType(FieldDescriptorProto.Type.TYPE_MESSAGE).setTypeName("." + full + "." + entryName);
        if (peek().is("[")) fieldOptions(f);
        expect(";");
        m.addField(f);
    }

    /** protoc's ToCamelCase(name, lower_first=false): drop underscores, upper-case the letter after each, and the first. */
    static String camel(String name) {
        StringBuilder b = new StringBuilder();
        boolean up = true;
        for (char c : name.toCharArray()) {
            if (c == '_') { up = true; continue; }
            if (up && Character.isLowerCase(c)) b.append(Character.toUpperCase(c)); else b.append(c);
            up = false;
        }
        return b.toString();
    }

    private static void setType(FieldDescriptorProto.Builder f, String type) {
        FieldDescriptorProto.Type t = SCALARS.get(type);
        if (t != null) f.setType(t);
        else f.setTypeName(type);   // message or enum: buildFrom decides and resolves the scope
    }

    private void fieldOptions(FieldDescriptorProto.Builder f) {
        expect("[");
        while (true) {
            Tok t = peek();
            String name;
            if (t.is("(")) { next(); name = "(" + fullIdent() + ")"; expect(")"); while (peek().is(".")) { next(); name += "." + ident(); } }
            else name = fullIdent();
            expect("=");
            if (name.equals("json_name")) {
                f.setJsonName(string());
            } else if (name.equals("default")) {
                String d = constantText();
                // protoc keeps a bytes default C-escaped (protobuf-java unescapes it); other defaults are plain text
                f.setDefaultValue(f.getType() == FieldDescriptorProto.Type.TYPE_BYTES ? cEscape(d) : d);
            } else if (name.equals("packed")) {
                boolean packed = Boolean.parseBoolean(ident());
                f.setOptions(f.getOptions().toBuilder().setPacked(packed));
            } else if (name.equals("deprecated")) {
                boolean dep = Boolean.parseBoolean(ident());
                f.setOptions(f.getOptions().toBuilder().setDeprecated(dep));
            } else {
                skipConstant();
            }
            if (peek().is(",")) { next(); continue; }
            expect("]");
            return;
        }
    }

    private EnumDescriptorProto enumDef() {
        String name = ident();
        EnumDescriptorProto.Builder e = EnumDescriptorProto.newBuilder().setName(name);
        expect("{");
        while (!peek().is("}")) {
            Tok t = peek();
            if (t.is(";")) { next(); continue; }
            if (t.is("option")) { next(); skipOptionStatement(); continue; }
            if (t.is("reserved")) { next(); skipStatement(); continue; }
            String vn = ident();
            expect("=");
            long n = intLit();
            if (n < Integer.MIN_VALUE || n > Integer.MAX_VALUE) throw err(t, "enum value out of range: " + n);
            if (peek().is("[")) { next(); skipUntilClose("[", "]"); }
            expect(";");
            e.addValue(EnumValueDescriptorProto.newBuilder().setName(vn).setNumber((int) n));
        }
        next();
        if (e.getValueCount() == 0) throw err(peek(), "enum " + name + " has no values");
        return e.build();
    }

    private ServiceDescriptorProto service() {
        String name = ident();
        ServiceDescriptorProto.Builder s = ServiceDescriptorProto.newBuilder().setName(name);
        expect("{");
        while (!peek().is("}")) {
            Tok t = peek();
            if (t.is(";")) { next(); continue; }
            if (t.is("option")) { next(); skipOptionStatement(); continue; }
            if (!t.is("rpc")) throw err(t, "expected rpc in service " + name + ", got '" + t.text + "'");
            next();
            MethodDescriptorProto.Builder m = MethodDescriptorProto.newBuilder().setName(ident());
            expect("(");
            if (isStreamKeyword()) { next(); m.setClientStreaming(true); }
            m.setInputType(typeName());
            expect(")");
            if (!ident().equals("returns")) throw err(t, "expected returns");
            expect("(");
            if (isStreamKeyword()) { next(); m.setServerStreaming(true); }
            m.setOutputType(typeName());
            expect(")");
            if (peek().is("{")) skipBlock(); else expect(";");
            s.addMethod(m);
        }
        next();
        return s.build();
    }

    // ------------------------------------------------------------------ pieces

    /** protoc's CEscape: printable ASCII as is (with \\ ' " escaped), every other byte as a 3-digit octal escape. */
    static String cEscape(String s) {
        StringBuilder b = new StringBuilder();
        for (byte x : s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)) {
            int c = x & 0xff;
            if (c == '\\' || c == '\'' || c == '"') b.append('\\').append((char) c);
            else if (c >= 0x20 && c < 0x7f) b.append((char) c);
            else b.append('\\').append((char) ('0' + (c >> 6))).append((char) ('0' + ((c >> 3) & 7))).append((char) ('0' + (c & 7)));
        }
        return b.toString();
    }

    /** {@code stream} before a type is the keyword; {@code stream.X} or {@code (stream)} is a type named stream. */
    private boolean isStreamKeyword() {
        return peek().is("stream") && !peek(1).is(")") && !peek(1).is(".");
    }

    private String typeName() {
        StringBuilder b = new StringBuilder();
        if (peek().is(".")) { next(); b.append('.'); }
        b.append(ident());
        while (peek().is(".")) { next(); b.append('.').append(ident()); }
        return b.toString();
    }

    private String fullIdent() {
        StringBuilder b = new StringBuilder(ident());
        while (peek().is(".")) { next(); b.append('.').append(ident()); }
        return b.toString();
    }

    private String ident() {
        Tok t = next();
        if (t.kind != Kind.IDENT) throw err(t, "expected a name, got '" + t.text + "'");
        return t.text;
    }

    private String string() {
        Tok t = next();
        if (t.kind != Kind.STRING) throw err(t, "expected a string, got '" + t.text + "'");
        StringBuilder b = new StringBuilder(t.value);
        while (peek().kind == Kind.STRING) b.append(next().value);   // adjacent literals concatenate
        return b.toString();
    }

    private long intLit() {
        Tok t = next();
        boolean neg = false;
        if (t.is("-")) { neg = true; t = next(); }
        if (t.kind != Kind.NUMBER) throw err(t, "expected a number, got '" + t.text + "'");
        String s = t.text;
        long v;
        try {
            if (s.startsWith("0x") || s.startsWith("0X")) v = Long.parseUnsignedLong(s.substring(2), 16);
            else if (s.length() > 1 && s.startsWith("0")) v = Long.parseLong(s.substring(1), 8);
            else v = Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw err(t, "not an integer: " + s);
        }
        return neg ? -v : v;
    }

    /** A scalar constant as protoc stores it in default_value. */
    private String constantText() {
        Tok t = peek();
        if (t.kind == Kind.STRING) return string();
        if (t.is("-")) { next(); return "-" + next().text; }
        if (t.is("+")) { next(); }
        return next().text;
    }

    private void skipConstant() {
        Tok t = peek();
        if (t.is("{")) { next(); skipUntilClose("{", "}"); return; }
        if (t.kind == Kind.STRING) { string(); return; }
        if (t.is("-") || t.is("+")) next();
        Tok v = next();
        if (v.kind == Kind.IDENT) { while (peek().is(".")) { next(); ident(); } }
    }

    private void skipOptionStatement() {
        // option name = constant ;   (constant may be an aggregate { ... })
        while (!peek().is("=")) { if (atEnd() || peek().is(";")) throw err(peek(), "bad option"); next(); }
        next();
        skipConstant();
        expect(";");
    }

    private void skipStatement() {
        while (!peek().is(";")) { if (atEnd()) throw err(peek(), "unexpected end of file"); next(); }
        next();
    }

    private void skipBlock() {
        expect("{");
        skipUntilClose("{", "}");
    }

    private void skipUntilClose(String open, String close) {
        int depth = 1;
        while (depth > 0) {
            if (atEnd()) throw err(peek(), "missing '" + close + "'");
            Tok t = next();
            if (t.kind == Kind.SYMBOL && t.text.equals(open)) depth++;
            else if (t.kind == Kind.SYMBOL && t.text.equals(close)) depth--;
        }
    }

    private void expect(String s) {
        Tok t = next();
        if (!(t.kind == Kind.SYMBOL && t.text.equals(s))) throw err(t, "expected '" + s + "', got '" + t.text + "'");
    }

    private boolean atEnd() { return peek().kind == Kind.EOF; }
    private Tok peek() { return toks.get(Math.min(pos, toks.size() - 1)); }
    private Tok peek(int ahead) { return toks.get(Math.min(pos + ahead, toks.size() - 1)); }
    private Tok next() { Tok t = peek(); if (pos < toks.size() - 1) pos++; return t; }

    private ProtoParseException err(Tok t, String msg) {
        return new ProtoParseException(fileName + ":" + t.line + ": " + msg);
    }

    // ------------------------------------------------------------------ lexer

    private enum Kind { IDENT, NUMBER, STRING, SYMBOL, EOF }

    private static final class Tok {
        final Kind kind; final String text; final String value; final int line;
        Tok(Kind kind, String text, String value, int line) { this.kind = kind; this.text = text; this.value = value; this.line = line; }
        /** Names and symbols compare by text; a string literal never equals a keyword. */
        boolean is(String s) { return kind != Kind.STRING && kind != Kind.EOF && text.equals(s); }
    }

    private static List<Tok> tokenize(String file, String s) {
        List<Tok> out = new ArrayList<>();
        int i = 0, line = 1, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') { line++; i++; continue; }
            if (Character.isWhitespace(c) || c == '﻿') { i++; continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') { while (i < n && s.charAt(i) != '\n') i++; continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) throw new ProtoParseException(file + ":" + line + ": unterminated comment");
                for (int k = i; k < end; k++) if (s.charAt(k) == '\n') line++;
                i = end + 2; continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int st = i;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
                String w = s.substring(st, i);
                out.add(new Tok(Kind.IDENT, w, w, line));
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                int st = i;
                i++;
                while (i < n) {
                    char d = s.charAt(i);
                    if (Character.isLetterOrDigit(d) || d == '.' || d == '_') { i++; continue; }
                    if ((d == '+' || d == '-') && (s.charAt(i - 1) == 'e' || s.charAt(i - 1) == 'E')
                            && !s.substring(st, i).startsWith("0x") && !s.substring(st, i).startsWith("0X")) { i++; continue; }
                    break;
                }
                String w = s.substring(st, i);
                out.add(new Tok(Kind.NUMBER, w, w, line));
                continue;
            }
            if (c == '"' || c == '\'') {
                int st = i++;
                StringBuilder v = new StringBuilder();
                while (true) {
                    if (i >= n || s.charAt(i) == '\n') throw new ProtoParseException(file + ":" + line + ": unterminated string");
                    char d = s.charAt(i);
                    if (d == c) { i++; break; }
                    if (d == '\\' && i + 1 < n) {
                        char e = s.charAt(i + 1);
                        i += 2;
                        switch (e) {
                            case 'n': v.append('\n'); break;
                            case 't': v.append('\t'); break;
                            case 'r': v.append('\r'); break;
                            case 'a': v.append('\u0007'); break;
                            case 'b': v.append('\b'); break;
                            case 'f': v.append('\f'); break;
                            case 'v': v.append('\u000B'); break;
                            case 'u': case 'U': {
                                int len = e == 'u' ? 4 : 8, end = i;
                                while (end < n && end < i + len && Character.digit(s.charAt(end), 16) >= 0) end++;
                                if (end != i + len) throw new ProtoParseException(file + ":" + line + ": bad \\" + e + " escape");
                                v.appendCodePoint(Integer.parseInt(s.substring(i, end), 16));
                                i = end; break;
                            }
                            case '0': case '1': case '2': case '3': case '4': case '5': case '6': case '7': {
                                int st2 = i - 1, end = st2;
                                while (end < n && end < st2 + 3 && s.charAt(end) >= '0' && s.charAt(end) <= '7') end++;
                                v.append((char) Integer.parseInt(s.substring(st2, end), 8));
                                i = end; break;
                            }
                            case 'x': case 'X': {
                                int end = i;
                                while (end < n && end < i + 2 && Character.digit(s.charAt(end), 16) >= 0) end++;
                                if (end == i) throw new ProtoParseException(file + ":" + line + ": bad \\x escape");
                                v.append((char) Integer.parseInt(s.substring(i, end), 16));
                                i = end; break;
                            }
                            default: v.append(e);
                        }
                        continue;
                    }
                    v.append(d);
                    i++;
                }
                out.add(new Tok(Kind.STRING, s.substring(st, i), v.toString(), line));
                continue;
            }
            out.add(new Tok(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), line));
            i++;
        }
        out.add(new Tok(Kind.EOF, "<end of file>", "", line));
        return out;
    }

    /** For tests and diagnostics: the message/enum names a file declares, fully qualified. */
    static Map<String, String> declaredTypes(FileDescriptorProto f) {
        Map<String, String> m = new LinkedHashMap<>();
        String p = f.getPackage().isEmpty() ? "" : f.getPackage() + ".";
        for (DescriptorProto d : f.getMessageTypeList()) collect(p, d, m);
        for (EnumDescriptorProto e : f.getEnumTypeList()) m.put(p + e.getName(), "enum");
        return m;
    }

    private static void collect(String p, DescriptorProto d, Map<String, String> m) {
        m.put(p + d.getName(), "message");
        for (DescriptorProto n : d.getNestedTypeList()) collect(p + d.getName() + ".", n, m);
        for (EnumDescriptorProto e : d.getEnumTypeList()) m.put(p + d.getName() + "." + e.getName(), "enum");
    }
}
