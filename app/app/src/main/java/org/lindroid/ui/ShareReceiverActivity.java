package org.lindroid.ui;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public class ShareReceiverActivity extends Activity {
    private static final String TAG = "ShareReceiverActivity";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIncoming(getIntent());
        finish();
    }

    private void handleIncoming(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String type = intent.getType();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (stream != null) {
                copyUriAndNotify(stream, type);
                return;
            }
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text != null) {
                ShareSocketServer.notifyIncomingShare("text", text.toString(), type);
                Toast.makeText(this, "Sent text to Lindroid", Toast.LENGTH_SHORT).show();
            }
        } else if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            ShareSocketServer.notifyIncomingShare("url", intent.getData().toString(), type != null ? type : "text/uri-list");
            Toast.makeText(this, "Sent URL to Lindroid", Toast.LENGTH_SHORT).show();
        }
    }

    private void copyUriAndNotify(Uri uri, String mime) {
        try {
            File dir = new File(ShareSocketServer.SHARED_HOST_DIR);
            dir.mkdirs();
            String name = queryDisplayName(uri);
            File dst = new File(dir, name);
            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(dst)) {
                if (in == null) return;
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            dst.setReadable(true, false);
            dst.setWritable(true, false);
            String contPath = ShareSocketServer.SHARED_CONT_DIR + "/" + name;
            ShareSocketServer.notifyIncomingShare("file", contPath, mime);
            Toast.makeText(this, "Shared to " + contPath, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Log.e(TAG, "Failed to receive shared URI", e);
            Toast.makeText(this, "Failed to share file to Lindroid", Toast.LENGTH_SHORT).show();
        }
    }

    private String queryDisplayName(Uri uri) {
        String result = null;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) result = cursor.getString(idx);
            }
        } catch (Exception ignored) {}
        if (result == null || result.isEmpty()) {
            String last = uri.getLastPathSegment();
            result = (last != null && !last.isEmpty()) ? last : ("shared_" + System.currentTimeMillis());
        }
        return result.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
