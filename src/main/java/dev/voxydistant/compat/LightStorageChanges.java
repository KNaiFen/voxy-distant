package dev.voxydistant.compat;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;

public interface LightStorageChanges {
    ThreadLocal<SectionPos> LOAD_NOTIFICATION = new ThreadLocal<>();
    void distant$filled(long section);

    final class Tracker {
        private LongOpenHashSet modified;

        public void recordBlock(long block) {
            if (modified == null) modified = new LongOpenHashSet();
            SectionPos.aroundAndAtBlockPos(block, modified::add);
        }

        public void recordSection(long section) {
            if (modified == null) modified = new LongOpenHashSet();
            for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++)
                modified.add(SectionPos.offset(section, x, y, z));
        }

        public boolean isLoadNotification(boolean server, SectionPos section) {
            return server && (modified == null || !modified.contains(section.asLong()));
        }

        public void clear() {
            if (modified != null) modified.clear();
        }
    }
}
