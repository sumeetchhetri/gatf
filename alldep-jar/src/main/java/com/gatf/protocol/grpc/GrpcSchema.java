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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.google.protobuf.AnyProto;
import com.google.protobuf.ApiProto;
import com.google.protobuf.DescriptorProtos;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorSet;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.DescriptorValidationException;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.google.protobuf.Descriptors.MethodDescriptor;
import com.google.protobuf.Descriptors.ServiceDescriptor;
import com.google.protobuf.DurationProto;
import com.google.protobuf.EmptyProto;
import com.google.protobuf.FieldMaskProto;
import com.google.protobuf.SourceContextProto;
import com.google.protobuf.StructProto;
import com.google.protobuf.TimestampProto;
import com.google.protobuf.TypeProto;
import com.google.protobuf.WrappersProto;
import com.google.protobuf.util.JsonFormat;

/**
 * Δ165: the services and messages known for a call, linked from {@code FileDescriptorProto}s that came from a
 * descriptor set, parsed {@code .proto} files or server reflection. Finds a method by name and carries the type
 * registry that JSON needs for {@code google.protobuf.Any}. No network and no gRPC types: pure protobuf.
 */
public final class GrpcSchema {

    /** google/protobuf/*.proto, always available without a file. */
    static final Map<String, FileDescriptor> WELL_KNOWN = new LinkedHashMap<>();
    static {
        for (FileDescriptor f : new FileDescriptor[] {
                AnyProto.getDescriptor(), ApiProto.getDescriptor(), DescriptorProtos.getDescriptor(),
                DurationProto.getDescriptor(), EmptyProto.getDescriptor(), FieldMaskProto.getDescriptor(),
                SourceContextProto.getDescriptor(), StructProto.getDescriptor(), TimestampProto.getDescriptor(),
                TypeProto.getDescriptor(), WrappersProto.getDescriptor() }) {
            WELL_KNOWN.put(f.getName(), f);
        }
    }

    private final Map<String, FileDescriptor> files;
    private final JsonFormat.TypeRegistry registry;

    private GrpcSchema(Map<String, FileDescriptor> files) {
        this.files = files;
        JsonFormat.TypeRegistry.Builder b = JsonFormat.TypeRegistry.newBuilder();
        for (FileDescriptor f : files.values()) for (Descriptor d : f.getMessageTypes()) b.add(d);
        this.registry = b.build();
    }

    public Collection<FileDescriptor> files() { return files.values(); }
    public JsonFormat.TypeRegistry typeRegistry() { return registry; }

    // ------------------------------------------------------------------ building

    /** Links the given protos (any order); missing imports are looked up with {@code fetch} (may be null). */
    public static GrpcSchema link(Collection<FileDescriptorProto> protos, Function<String, FileDescriptorProto> fetch) {
        Map<String, FileDescriptorProto> byName = new LinkedHashMap<>();
        for (FileDescriptorProto p : protos) byName.putIfAbsent(p.getName(), p);
        Map<String, FileDescriptor> built = new LinkedHashMap<>();
        for (String name : new ArrayList<>(byName.keySet())) build(name, byName, fetch, built, new HashSet<>());
        return new GrpcSchema(built);
    }

    private static FileDescriptor build(String name, Map<String, FileDescriptorProto> byName,
            Function<String, FileDescriptorProto> fetch, Map<String, FileDescriptor> built, Set<String> stack) {
        FileDescriptor done = built.get(name);
        if (done != null) return done;
        FileDescriptorProto p = byName.get(name);
        if (p == null && fetch != null) {
            p = fetch.apply(name);
            if (p != null) byName.put(name, p);
        }
        if (p == null) {
            FileDescriptor wk = WELL_KNOWN.get(name);
            if (wk != null) { built.put(name, wk); return wk; }
            throw new IllegalArgumentException("import not found: " + name);
        }
        if (!stack.add(name)) throw new IllegalArgumentException("import cycle at " + name);
        FileDescriptor[] deps = new FileDescriptor[p.getDependencyCount()];
        for (int i = 0; i < deps.length; i++) {
            String dep = p.getDependency(i);
            FileDescriptor wk = WELL_KNOWN.get(dep);
            // a well-known file that the source also sent is used as sent only when it is not the bundled one
            deps[i] = wk != null && !byName.containsKey(dep) ? wk : build(dep, byName, fetch, built, stack);
        }
        stack.remove(name);
        try {
            FileDescriptor fd = FileDescriptor.buildFrom(p, deps);
            built.put(name, fd);
            return fd;
        } catch (DescriptorValidationException e) {
            throw new IllegalArgumentException(name + ": " + e.getMessage(), e);
        }
    }

    /** A binary {@code FileDescriptorSet} (protoc {@code --descriptor_set_out}, ideally with {@code --include_imports}). */
    public static GrpcSchema fromDescriptorSet(InputStream in) throws IOException {
        FileDescriptorSet set = FileDescriptorSet.parseFrom(in);
        return link(set.getFileList(), null);
    }

    /**
     * {@code .proto} files parsed with {@link ProtoParser}. Each listed file is named by its path relative to the first
     * import root that contains it (protoc's rule), so imports between them line up.
     */
    public static GrpcSchema fromProtoFiles(List<File> protoFiles, List<File> importRoots) throws IOException {
        List<File> roots = new ArrayList<>(importRoots);
        for (File f : protoFiles) {
            File parent = f.getAbsoluteFile().getParentFile();
            if (parent != null && !roots.contains(parent)) roots.add(parent);
        }
        List<FileDescriptorProto> parsed = new ArrayList<>();
        for (File f : protoFiles) {
            if (!f.isFile()) throw new IOException("proto file not found: " + f);
            parsed.add(ProtoParser.parse(importName(f, roots), read(f)));
        }
        Function<String, FileDescriptorProto> fetch = name -> {
            if (WELL_KNOWN.containsKey(name)) return null;
            for (File root : roots) {
                File c = new File(root, name);
                if (c.isFile() && isInside(root, c)) {
                    try { return ProtoParser.parse(name, read(c)); }
                    catch (IOException e) { throw new IllegalArgumentException("cannot read " + c + ": " + e.getMessage(), e); }
                }
            }
            return null;
        };
        return link(parsed, fetch);
    }

    private static String importName(File f, List<File> roots) throws IOException {
        File cf = f.getCanonicalFile();
        for (File root : roots) {
            File cr = root.getCanonicalFile();
            if (isInside(cr, cf)) {
                return cr.toPath().relativize(cf.toPath()).toString().replace(File.separatorChar, '/');
            }
        }
        return f.getName();
    }

    private static boolean isInside(File root, File f) {
        try {
            return f.getCanonicalFile().toPath().startsWith(root.getCanonicalFile().toPath());
        } catch (IOException e) {
            return false;
        }
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ lookup

    /** The service name part of a method reference ({@code pkg.Svc/M} or {@code pkg.Svc.M}). */
    public static String serviceOf(String methodRef) {
        String[] sm = split(methodRef);
        return sm[0];
    }

    /** {@code [service, method]} from {@code pkg.Svc/M}, {@code /pkg.Svc/M} or {@code pkg.Svc.M}. */
    static String[] split(String methodRef) {
        String r = methodRef == null ? "" : methodRef.trim();
        if (r.startsWith("/")) r = r.substring(1);
        int slash = r.lastIndexOf('/');
        int cut = slash >= 0 ? slash : r.lastIndexOf('.');
        if (cut <= 0 || cut == r.length() - 1) throw new IllegalArgumentException("method must look like package.Service/Method: " + methodRef);
        return new String[] { r.substring(0, cut), r.substring(cut + 1) };
    }

    /** The method, or an exception that lists what the schema does have. */
    public MethodDescriptor findMethod(String methodRef) {
        String[] sm = split(methodRef);
        List<ServiceDescriptor> matches = new ArrayList<>();
        for (FileDescriptor f : files.values()) {
            for (ServiceDescriptor s : f.getServices()) {
                if (s.getFullName().equals(sm[0])) { matches.clear(); matches.add(s); break; }
                if (s.getName().equals(sm[0]) || s.getFullName().endsWith("." + sm[0])) matches.add(s);
            }
            if (matches.size() == 1 && matches.get(0).getFullName().equals(sm[0])) break;
        }
        if (matches.isEmpty()) throw new IllegalArgumentException("service " + sm[0] + " not found; known services: " + serviceNames());
        if (matches.size() > 1) throw new IllegalArgumentException("service name " + sm[0] + " is ambiguous: " + names(matches) + "; use the full name");
        MethodDescriptor m = matches.get(0).findMethodByName(sm[1]);
        if (m == null) {
            List<String> ms = new ArrayList<>();
            for (MethodDescriptor x : matches.get(0).getMethods()) ms.add(x.getName());
            throw new IllegalArgumentException("method " + sm[1] + " not found in " + matches.get(0).getFullName() + "; it has " + ms);
        }
        return m;
    }

    public List<String> serviceNames() {
        List<String> out = new ArrayList<>();
        for (FileDescriptor f : files.values()) for (ServiceDescriptor s : f.getServices()) out.add(s.getFullName());
        return out;
    }

    private static List<String> names(List<ServiceDescriptor> ss) {
        List<String> out = new ArrayList<>();
        for (ServiceDescriptor s : ss) out.add(s.getFullName());
        return out;
    }
}
