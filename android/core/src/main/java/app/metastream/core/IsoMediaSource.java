package app.metastream.core;

import com.debugly.fsplayer.player.misc.IMediaDataSource;
import java.io.IOException;

/**
 * Bridges {@link IsoDataSource} (115 CDN range reader driven by the server's
 * physical extent map) to FSPlayer's IMediaDataSource callback interface, so
 * the native FFmpeg demuxer can open and seek a Blu-ray ISO's main stream
 * without any server-side relay or transcoding.
 */
public final class IsoMediaSource implements IMediaDataSource {
    private final IsoDataSource reader;
    private final Object lock = new Object();

    public IsoMediaSource(Core core, String id) {
        this.reader = new IsoDataSource(core, id);
    }

    @Override
    public int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
        synchronized (lock) {
            if (size <= 0) {
                // FSPlayer probes seek targets with a zero-length read: valid
                // positions answer 0, positions at/after EOF answer -1.
                long total = reader.size();
                if (total <= 0) total = reader.open();
                return position >= 0 && position < total ? 0 : -1;
            }
            if (reader.size() <= 0) reader.open();
            return reader.readAt(position, buffer, offset, size);
        }
    }

    @Override
    public long getSize() throws IOException {
        synchronized (lock) {
            return reader.open();
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (lock) {
            reader.close();
        }
    }
}
