package io.github.carloslimajlle.liquimanager.intellij.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import liquibase.resource.AbstractResource;
import liquibase.resource.AbstractResourceAccessor;
import liquibase.resource.Resource;
import liquibase.resource.ResourceAccessor;

/**
 * Serves ONE path from memory and everything else from {@code delegate}.
 *
 * <p>The editor checks what the developer is typing, not what was last saved: the changelog being edited comes
 * from the buffer, and the files it includes come from disk as Liquibase would read them. Serving the buffer under
 * the file's own path (rather than from a temporary copy) keeps the changeset identity {@code id::author::filePath}
 * the same one the pipeline computes, and keeps {@code relativeToChangelogFile} includes resolving to the real
 * neighbours.
 */
final class OverlayResourceAccessor extends AbstractResourceAccessor {

    private final String path;
    private final byte[] content;
    private final ResourceAccessor delegate;

    OverlayResourceAccessor(String path, String content, ResourceAccessor delegate) {
        this.path = normalize(path);
        this.content = content.getBytes(StandardCharsets.UTF_8);
        this.delegate = delegate;
    }

    @Override
    public List<Resource> search(String searchPath, boolean recursive) throws IOException {
        List<Resource> found = delegate.search(searchPath, recursive);
        List<Resource> out = new ArrayList<>();
        boolean served = false;
        if (found != null) {
            for (Resource resource : found) {
                if (isOverlay(resource.getPath())) {
                    if (!served) {
                        out.add(new BufferResource());
                        served = true;
                    }
                } else {
                    out.add(resource);
                }
            }
        }
        if (!served && isUnder(normalize(searchPath), recursive)) {
            out.add(new BufferResource());
        }
        return out;
    }

    @Override
    public List<Resource> getAll(String requested) throws IOException {
        if (isOverlay(requested)) {
            return List.of(new BufferResource());
        }
        List<Resource> found = delegate.getAll(requested);
        return found == null ? List.of() : found;
    }

    @Override
    public List<String> describeLocations() {
        List<String> out = new ArrayList<>(delegate.describeLocations());
        out.add(0, "editor buffer of " + path);
        return out;
    }

    @Override
    public void close() throws Exception {
        delegate.close();
    }

    private boolean isOverlay(String candidate) {
        return candidate != null && path.equals(normalize(candidate));
    }

    private boolean isUnder(String directory, boolean recursive) {
        String prefix = directory.isEmpty() || directory.endsWith("/") ? directory : directory + "/";
        if (!path.startsWith(prefix)) {
            return false;
        }
        return recursive || path.indexOf('/', prefix.length()) < 0;
    }

    /**
     * The form two Liquibase paths are compared in: forward slashes, no {@code classpath:} prefix, no leading slash,
     * and no {@code .} or {@code ..} segments.
     */
    static String normalize(String raw) {
        String p = raw == null ? "" : raw.trim().replace('\\', '/');
        if (p.regionMatches(true, 0, "classpath:", 0, "classpath:".length())) {
            p = p.substring("classpath:".length());
        }
        List<String> segments = new ArrayList<>();
        for (String segment : p.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..") && !segments.isEmpty() && !segments.get(segments.size() - 1).equals("..")) {
                segments.remove(segments.size() - 1);
            } else {
                segments.add(segment);
            }
        }
        return String.join("/", segments);
    }

    /** The changelog being edited, as it stands in the editor. */
    private final class BufferResource extends AbstractResource {

        BufferResource() {
            super(path, uriOf(path));
        }

        @Override
        public InputStream openInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public boolean exists() {
            return true;
        }

        @Override
        public Resource resolve(String other) {
            return lookUp(resolvePath(other));
        }

        @Override
        public Resource resolveSibling(String other) {
            return lookUp(resolveSiblingPath(other));
        }

        private Resource lookUp(String other) {
            try {
                return OverlayResourceAccessor.this.get(other);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private static URI uriOf(String path) {
        try {
            return new URI("lqm-editor", null, "/" + path, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("not a usable changelog path: " + path, e);
        }
    }
}
