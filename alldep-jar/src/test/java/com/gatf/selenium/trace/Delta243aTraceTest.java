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
package com.gatf.selenium.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ243a items 4 and 6: the Watch result comes back before the trace video is encoded (the bundle is completed in the
 * background, and the report says so with {@code pendingAssets}); odd-sized frames (a 937x891 Grid window) still give a
 * video; a closed browser is never asked anything while its trace stops.
 */
class Delta243aTraceTest {

    /** A browser with a screencast only; records every call; hands the video listener out. */
    private static BrowserControl browser(List<String> calls, AtomicReference<VideoListener> video) {
        return (BrowserControl) Proxy.newProxyInstance(Delta243aTraceTest.class.getClassLoader(),
                new Class<?>[] { BrowserControl.class }, (p, m, a) -> {
                    if (m.getName().equals("supports")) return a[0] == Capability.SCREENCAST;
                    calls.add(m.getName());
                    if (m.getName().equals("enableVideo") && a != null && a[0] instanceof VideoListener) { video.set((VideoListener) a[0]); return null; }
                    if (m.isDefault()) return InvocationHandler.invokeDefault(p, m, a);
                    return m.getReturnType() == boolean.class ? Boolean.FALSE : null;
                });
    }

    private static byte[] jpeg(int w, int h, int i) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color((i * 40) % 255, 80, 160));
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private static TraceRecorder recorder(Path wd, List<String> calls, int w, int h) throws Exception {
        AtomicReference<VideoListener> v = new AtomicReference<VideoListener>();
        TraceRecorder r = TraceRecorder.attach(browser(calls, v), new TraceConfig().setEnableTrace(true).setVideo(true), wd, "w.sel", "chrome");
        assertThat(v.get()).as("the recorder listens to the screencast").isNotNull();
        for (int i = 0; i < 6; i++) v.get().onFrame(jpeg(w, h, i), 1000L + i * 200L);
        return r;
    }

    private static List<String> names(Path zip) throws Exception {
        try (ZipFile z = new ZipFile(zip.toFile())) {
            return Collections.list(z.entries()).stream().map(e -> e.getName()).collect(Collectors.toList());
        }
    }

    @Test
    void oddSizedFramesStillMakeAVideo(@TempDir Path dir) throws Exception {
        TraceRecorder r = recorder(dir.resolve(".trace/trace-odd"), new CopyOnWriteArrayList<String>(), 937, 891);
        Path zip = r.writeZip(dir.resolve("odd-trace.zip"));
        // base: jcodec refused a 937-wide frame for YUV 4:2:0, so the bundle kept the raw frames (and a broken, empty video.mp4)
        assertThat(names(zip)).contains("video.mp4").noneMatch(n -> n.startsWith("frames/"));
        try (ZipFile z = new ZipFile(zip.toFile())) {
            assertThat(z.getEntry("video.mp4").getSize()).isGreaterThan(100);
        }
        BufferedImage even = VideoMuxer.even(new BufferedImage(937, 891, BufferedImage.TYPE_INT_RGB));
        assertThat(even.getWidth()).isEqualTo(936);
        assertThat(even.getHeight()).isEqualTo(890);
        BufferedImage ok = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
        assertThat(VideoMuxer.even(ok)).isSameAs(ok);
    }

    @Test
    void aDeferredVideoIsAddedToTheBundleAfterTheResult(@TempDir Path dir) throws Exception {
        Path wd = dir.resolve(".trace/trace-def");
        TraceRecorder r = recorder(wd, new CopyOnWriteArrayList<String>(), 320, 240);
        r.setDeferVideo(true);
        Path zip = r.writeZip(dir.resolve("def-trace.zip"));
        assertThat(names(zip)).contains("metadata.json").doesNotContain("video.mp4");
        assertThat(wd).as("the frames wait in the working dir").isDirectory();
        Runnable fin = r.finishVideo();
        assertThat(fin).isNotNull();
        fin.run();
        assertThat(names(zip)).contains("video.mp4", "metadata.json").noneMatch(n -> n.startsWith("frames/"));
        assertThat(wd).doesNotExist();
    }

    @Test
    void theReportShowsPendingAssetsUntilTheBackgroundWorkEnds(@TempDir Path dir) throws Exception {
        Path zip = dir.resolve("p-trace.zip");
        Files.write(zip, new byte[] { 1 });
        Path sidecar = dir.resolve("p.data.json");
        Files.write(sidecar, "{\"status\":true}".getBytes(StandardCharsets.UTF_8));
        CountDownLatch go = new CountDownLatch(1);
        TraceFinisher.submit(zip, () -> {
            try { go.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        TraceFinisher.attachReport(zip, sidecar);
        assertThat(TraceFinisher.pending(zip)).isTrue();
        assertThat(new String(Files.readAllBytes(sidecar), StandardCharsets.UTF_8)).contains("\"pendingAssets\":true").contains("\"status\":true");
        go.countDown();
        assertThat(TraceFinisher.awaitIdle(10_000)).isTrue();
        assertThat(new String(Files.readAllBytes(sidecar), StandardCharsets.UTF_8)).contains("\"pendingAssets\":false");
        // a report attached after the work is done is left as it is
        Path late = dir.resolve("late.data.json");
        Files.write(late, "{}".getBytes(StandardCharsets.UTF_8));
        TraceFinisher.attachReport(zip, late);
        assertThat(new String(Files.readAllBytes(late), StandardCharsets.UTF_8)).isEqualTo("{}");
    }

    @Test
    void twoJobsForOneBundleKeepTheReportPendingUntilBothEnd(@TempDir Path dir) throws Exception {
        Path zip = dir.resolve("two-trace.zip");
        Path a = dir.resolve("a.data.json"), b = dir.resolve("b.data.json");
        Files.write(a, "{}".getBytes(StandardCharsets.UTF_8));
        Files.write(b, "{}".getBytes(StandardCharsets.UTF_8));
        CountDownLatch first = new CountDownLatch(1), second = new CountDownLatch(1);
        TraceFinisher.submit(zip, () -> { try { first.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
        TraceFinisher.attachReport(zip, a);
        TraceFinisher.submit(zip, () -> { try { second.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
        TraceFinisher.attachReport(zip, b);
        first.countDown();
        Thread.sleep(300);
        assertThat(TraceFinisher.pending(zip)).isTrue();
        assertThat(new String(Files.readAllBytes(a), StandardCharsets.UTF_8)).contains("\"pendingAssets\":true");
        second.countDown();
        assertThat(TraceFinisher.awaitIdle(10_000)).isTrue();
        assertThat(new String(Files.readAllBytes(a), StandardCharsets.UTF_8)).contains("\"pendingAssets\":false");
        assertThat(new String(Files.readAllBytes(b), StandardCharsets.UTF_8)).contains("\"pendingAssets\":false");
    }

    @Test
    void aJvmStopClearsPendingAssets(@TempDir Path dir) throws Exception {
        Path zip = dir.resolve("s-trace.zip");
        Path sidecar = dir.resolve("s.data.json");
        Files.write(sidecar, "{}".getBytes(StandardCharsets.UTF_8));
        CountDownLatch go = new CountDownLatch(1);
        TraceFinisher.submit(zip, () -> {
            try { go.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        TraceFinisher.attachReport(zip, sidecar);
        assertThat(TraceFinisher.abandonAll()).isEqualTo(1);
        assertThat(new String(Files.readAllBytes(sidecar), StandardCharsets.UTF_8)).contains("\"pendingAssets\":false");
        assertThat(TraceFinisher.pending(zip)).isFalse();
        go.countDown();
        assertThat(TraceFinisher.awaitIdle(10_000)).isTrue();
    }

    @Test
    void aClosedBrowserIsNotAskedAnythingWhileItsTraceStops(@TempDir Path dir) throws Exception {
        List<String> calls = new CopyOnWriteArrayList<String>();
        TraceRecorder r = recorder(dir.resolve(".trace/trace-gone"), calls, 64, 48);
        calls.clear();
        r.browserGone();
        r.failure("Browser was closed during the run (line 5 in a.sel)");
        r.stop();
        assertThat(calls).as("no DevTools / BiDi call can wait on a dead browser").isEmpty();
        Path zip = r.writeZip(dir.resolve("gone-trace.zip"));
        assertThat(names(zip)).contains("metadata.json", "video.mp4");

        List<String> alive = new CopyOnWriteArrayList<String>();
        TraceRecorder r2 = recorder(dir.resolve(".trace/trace-alive"), alive, 64, 48);
        alive.clear();
        r2.stop();
        assertThat(alive).as("a live browser is still switched off as before").contains("disableVideo", "close");
    }
}
