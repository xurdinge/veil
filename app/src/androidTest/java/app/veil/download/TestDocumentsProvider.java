package app.veil.download;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.UUID;

/** A test-only SAF protocol destination, running without the target APK's dependencies. */
public class TestDocumentsProvider extends ContentProvider {
    private final java.util.Map<String, String> displayNames = new java.util.concurrent.ConcurrentHashMap<>();
    private File file(String id) {
        UUID.fromString(id);
        File root = new File(getContext().getCacheDir(), "documents");
        root.mkdirs();
        return new File(root, id);
    }
    private void row(MatrixCursor result, String id) {
        MatrixCursor.RowBuilder row = result.newRow();
        for (String column : result.getColumnNames()) {
            Object value = null;
            if (column.equals(Document.COLUMN_DOCUMENT_ID)) value = id;
            if (column.equals(Document.COLUMN_DISPLAY_NAME)) value = id.equals("root") ? "Test exports" : displayNames.getOrDefault(id, id);
            if (column.equals(Document.COLUMN_SIZE)) value = id.equals("root") ? 0L : file(id).length();
            row.add(value);
        }
    }
    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String id = DocumentsContract.getDocumentId(uri);
        MatrixCursor result = new MatrixCursor(projection != null ? projection : new String[] {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE});
        if ("children".equals(uri.getLastPathSegment())) {
            File root = new File(getContext().getCacheDir(), "documents");
            File[] files = root.listFiles();
            if (files != null) for (File item : files) row(result, item.getName());
        } else row(result, id);
        return result;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if ("1".equals(uri.getQueryParameter("slow"))) {
            final File destination = file(DocumentsContract.getDocumentId(uri));
            try {
                final ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                new Thread(() -> {
                    try (java.io.InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0]);
                         java.io.OutputStream output = new java.io.FileOutputStream(destination)) {
                        byte[] buffer = new byte[65536];
                        int count;
                        while ((count = input.read(buffer)) >= 0) { output.write(buffer, 0, count); Thread.sleep(2); }
                    } catch (IOException | InterruptedException ignored) { }
                }, "Test document writer").start();
                return pipe[1];
            } catch (IOException e) { throw new FileNotFoundException(e.getMessage()); }
        }
        return ParcelFileDescriptor.open(file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode));
    }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        Uri uri = (Uri) extras.getParcelable("uri");
        String id = DocumentsContract.getDocumentId(uri);
        Bundle result = new Bundle();
        if (method.equals("android:createDocument")) {
            if (!id.equals("root")) throw new IllegalArgumentException();
            String created = UUID.randomUUID().toString();
            displayNames.put(created, extras.getString(Document.COLUMN_DISPLAY_NAME, created));
            try { file(created).createNewFile(); } catch (IOException e) { throw new IllegalStateException(e); }
            result.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, created));
        } else if (method.equals("android:deleteDocument")) file(id).delete();
        else return super.call(method, arg, extras);
        return result;
    }
    @Override public String getType(Uri uri) { return "application/octet-stream"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
