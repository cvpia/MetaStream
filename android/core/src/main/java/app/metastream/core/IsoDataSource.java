package app.metastream.core;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Random-access reader for an ISO's main M2TS/VOB stream backed by 115 CDN range
 * requests and the server-provided physical extent map. Media bytes go directly
 * from 115 CDN to this device; only the small JSON plan is fetched from
 * MetaStream. Physical blocks use a bounded LRU cache and sequential prefetch
 * to avoid thousands of tiny CDN requests.
 *
 * Engine agnostic: {@link IsoMediaSource} adapts it to FSPlayer's
 * IMediaDataSource so the native FFmpeg demuxer can seek over it.
 */
public final class IsoDataSource {
    static final int BLOCK_SIZE = 2 * 1024 * 1024;
    private static final int CACHE_BLOCKS = 12; // 24 MiB per active stream.

    private final Core core;
    private final String id;
    private final Object cacheLock = new Object();
    private final LinkedHashMap<Long, byte[]> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<Long, byte[]> eldest) {
            return size() > CACHE_BLOCKS;
        }
    };
    private final Set<Long> prefetching = ConcurrentHashMap.newKeySet();
    private final Set<Call> calls = ConcurrentHashMap.newKeySet();

    private volatile Models.ISOClientPlan plan;
    private volatile boolean closed;
    private long position;

    public IsoDataSource(Core core, String id) {
        this.core = core;
        this.id = id;
    }

    /** Fetches the play plan if needed and returns the virtual stream length in bytes. */
    public synchronized long open() throws IOException {
        closed = false;
        if (plan == null) refreshPlan(false);
        Models.ISOClientPlan p = plan;
        if (p == null || p.size <= 0 || p.ranges == null || p.ranges.isEmpty()) {
            throw new IOException("ISO 直读播放计划为空");
        }
        return p.size;
    }

    /** Virtual stream length, or 0 before the plan has been fetched. */
    public long size() {
        Models.ISOClientPlan p = plan;
        return p == null ? 0 : p.size;
    }

    /** Reads up to {@code length} bytes at an absolute virtual offset; -1 at/after EOF. */
    public int readAt(long at, byte[] buffer, int offset, int length) throws IOException {
        if (closed) throw new IOException("ISO 播放已关闭");
        Models.ISOClientPlan p = plan;
        if (p == null || p.size <= 0 || p.ranges == null || p.ranges.isEmpty()) {
            throw new IOException("ISO 直读播放计划为空");
        }
        if (at >= p.size) return -1;
        if (at < 0) at = 0;
        if (length <= 0) return 0;
        final int want = (int) Math.min(length, p.size - at);
        int filled = 0;
        long pos = at;
        while (filled < want) {
            int ri = rangeAt(p.ranges, pos);
            if (ri < 0) throw new EOFException("ISO 物理分段映射不完整");
            Models.ISOPlanRange range = p.ranges.get(ri);
            long within = pos - range.virtualOffset;
            int n = (int) Math.min(want - filled, range.length - within);
            if (range.hole) {
                Arrays.fill(buffer, offset + filled, offset + filled + n, (byte) 0);
            } else {
                long physical = range.isoOffset + within;
                long blockOff = Math.floorDiv(physical, BLOCK_SIZE) * (long) BLOCK_SIZE;
                byte[] block = getBlock(blockOff);
                int inBlock = (int) (physical - blockOff);
                if (inBlock >= block.length) throw new EOFException("115 CDN 返回的 ISO 块过短");
                n = Math.min(n, block.length - inBlock);
                System.arraycopy(block, inBlock, buffer, offset + filled, n);
                prefetch(blockOff + BLOCK_SIZE);
            }
            pos += n;
            filled += n;
        }
        return filled;
    }

    /** Sequential read from the internal cursor (used by streaming callers). */
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int n = readAt(position, buffer, offset, length);
        if (n > 0) position += n;
        return n;
    }

    public void close() {
        closed = true;
        for (Call call : calls) call.cancel();
        calls.clear();
        prefetching.clear();
    }

    private void refreshPlan(boolean fresh) throws IOException {
        try {
            Models.ISOClientPlan next = core.meta.isoPlan(id, fresh);
            if (next == null || next.url == null || next.url.isEmpty()) {
                throw new IOException("服务器未返回 115 ISO 直链");
            }
            plan = next;
        } catch (ApiException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private byte[] cachedBlock(long off) {
        synchronized (cacheLock) {
            return cache.get(off);
        }
    }

    private byte[] getBlock(long off) throws IOException {
        byte[] hit = cachedBlock(off);
        if (hit != null) return hit;
        IOException last = null;
        for (int attempt = 0; attempt < 3 && !closed; attempt++) {
            Call call = null;
            try {
                Models.ISOClientPlan p = plan;
                Request req = new Request.Builder()
                        .url(p.url)
                        .header("User-Agent", p.userAgent == null || p.userAgent.isEmpty() ? Core.USER_AGENT : p.userAgent)
                        .header("Accept-Encoding", "identity")
                        .header("Range", "bytes=" + off + "-" + (off + BLOCK_SIZE - 1))
                        .build();
                call = core.api.okHttpClient().newCall(req);
                calls.add(call);
                try (Response resp = call.execute()) {
                    int code = resp.code();
                    if (code == 401 || code == 403 || code == 410) {
                        refreshPlan(true);
                        continue;
                    }
                    if (code == 416) throw new EOFException("ISO Range 超出文件末尾");
                    if (code != 206 && !(code == 200 && off == 0)) {
                        throw new IOException("115 CDN ISO Range HTTP " + code);
                    }
                    String contentRange = resp.header("Content-Range", "");
                    if (code == 206 && !contentRange.startsWith("bytes " + off + "-")) {
                        throw new IOException("115 CDN 返回了错误的 ISO Range");
                    }
                    ResponseBody body = resp.body();
                    if (body == null) throw new IOException("115 CDN 返回空 ISO 块");
                    byte[] data = readLimited(body.byteStream(), BLOCK_SIZE);
                    if (data.length == 0) throw new EOFException("ISO 块为空");
                    synchronized (cacheLock) {
                        cache.put(off, data);
                    }
                    return data;
                }
            } catch (IOException e) {
                last = e;
                if (e instanceof EOFException) throw e;
            } finally {
                if (call != null) calls.remove(call);
            }
        }
        if (closed) throw new IOException("ISO 播放已关闭");
        throw last == null ? new IOException("读取 115 ISO 数据失败") : last;
    }

    private void prefetch(long off) {
        Models.ISOClientPlan p = plan;
        if (closed || p == null || (p.isoSize > 0 && off >= p.isoSize)) return;
        if (cachedBlock(off) != null || !prefetching.add(off)) return;
        Request req = new Request.Builder()
                .url(p.url)
                .header("User-Agent", p.userAgent == null || p.userAgent.isEmpty() ? Core.USER_AGENT : p.userAgent)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=" + off + "-" + (off + BLOCK_SIZE - 1))
                .build();
        Call call = core.api.okHttpClient().newCall(req);
        calls.add(call);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                prefetching.remove(off);
                calls.remove(c);
            }

            @Override
            public void onResponse(Call c, Response resp) {
                try (Response r = resp) {
                    if (!closed && r.code() == 206) {
                        String cr = r.header("Content-Range", "");
                        ResponseBody body = r.body();
                        if (cr.startsWith("bytes " + off + "-") && body != null) {
                            byte[] data = readLimited(body.byteStream(), BLOCK_SIZE);
                            if (data.length > 0) {
                                synchronized (cacheLock) {
                                    cache.put(off, data);
                                }
                            }
                        }
                    }
                } catch (IOException ignored) {
                    // A later foreground read performs the authenticated retry.
                } finally {
                    prefetching.remove(off);
                    calls.remove(c);
                }
            }
        });
    }

    private static byte[] readLimited(InputStream in, int limit) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.min(limit, 256 * 1024));
        byte[] buf = new byte[64 * 1024];
        int left = limit;
        while (left > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, left));
            if (n < 0) break;
            out.write(buf, 0, n);
            left -= n;
        }
        return out.toByteArray();
    }

    static int rangeAt(List<Models.ISOPlanRange> ranges, long position) {
        if (ranges == null) return -1;
        int lo = 0;
        int hi = ranges.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Models.ISOPlanRange r = ranges.get(mid);
            if (position < r.virtualOffset) {
                hi = mid - 1;
            } else if (position >= r.virtualOffset + r.length) {
                lo = mid + 1;
            } else {
                found = mid;
                break;
            }
        }
        return found;
    }

    static List<Models.ISOPlanRange> singleRange(long virtualOffset, long isoOffset, long length) {
        Models.ISOPlanRange r = new Models.ISOPlanRange();
        r.virtualOffset = virtualOffset;
        r.isoOffset = isoOffset;
        r.length = length;
        return Collections.singletonList(r);
    }
}
