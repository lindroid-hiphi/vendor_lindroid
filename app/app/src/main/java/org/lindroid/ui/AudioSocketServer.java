package org.lindroid.ui;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class AudioSocketServer {
    private static final byte AUDIO_OUTPUT_PREFIX = 0x01;
    private static final byte AUDIO_INPUT_PREFIX = 0x02;

    private static final String TAG = "AudioSocketServer";

    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private final ExecutorService audioExecutor = Executors.newSingleThreadExecutor();

    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    private AudioTrack audioTrack;
    private AudioRecord audioRecord;

    public AudioSocketServer() {
        clientExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "failed to delete socket");
                }

                try {
                    // Must be SOCK_SEQPACKET to match module-lindroid.c
                    FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_SEQPACKET, 0);
                    Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.SOCKET_PATH));
                    Os.listen(socketFd, 50);

                    serverSocket = new LocalServerSocket(socketFd);
                    isRunning = true;
                    Log.i(TAG, "Server started at " + Constants.SOCKET_PATH);

                    initializeAudioTrack();
                    initializeAudioRecord();

                    while (isRunning) {
                        LocalSocket clientSocket = serverSocket.accept();
                        Log.i(TAG, "Accepted client");

                        try { if (!clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(clientSocket)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                        try { if (!audioExecutor.isShutdown()) audioExecutor.execute(() -> sendMicDataToSocket(clientSocket)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                    }
                } catch (ErrnoException e) {
                    Log.e(TAG, "Error setting up server socket", e);
                }
            } catch (IOException e) {
                Log.e(TAG, "Error starting server", e);
            }
        });
    }

    private void sendMicDataToSocket(LocalSocket clientSocket) {
        try (OutputStream outputStream = clientSocket.getOutputStream()) {
            // Cap below module-lindroid.c's 10241-byte recv() buffer
            int maxMicBytes = Math.min(
                    AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
                    10240
            );
            byte[] buffer = new byte[maxMicBytes + 1];

            while (isRunning) {
                Arrays.fill(buffer, (byte) 0);
                buffer[0] = AUDIO_INPUT_PREFIX;

                int bytesRead = audioRecord.read(buffer, 1, buffer.length - 1);
                if (bytesRead > 0) {
                    outputStream.write(buffer, 0, bytesRead + 1);
                } else if (bytesRead < 0) {
                    Log.e(TAG, "Error reading microphone data: " + bytesRead);
                    break;
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "Error sending microphone data to client", e);
        } finally {
            closeQuietly(clientSocket);
        }
    }

    private void initializeAudioTrack() {
        int sampleRate = 48000;
        int channelConfig = AudioFormat.CHANNEL_OUT_STEREO;
        int audioFormat = AudioFormat.ENCODING_PCM_16BIT;

        int minBufferSize = AudioTrack.getMinBufferSize(sampleRate, channelConfig, audioFormat);

        audioTrack = new AudioTrack(
                new AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build(),
                new AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelConfig)
                        .setEncoding(audioFormat)
                        .build(),
                minBufferSize,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
        );

        audioTrack.play();
    }

    @SuppressLint("MissingPermission")
    private void initializeAudioRecord() {
        int sampleRate = 48000;
        int channelConfig = AudioFormat.CHANNEL_IN_MONO;
        int audioFormat = AudioFormat.ENCODING_PCM_16BIT;
        int minBufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat);

        audioRecord = new AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                audioFormat,
                minBufferSize
        );

        audioRecord.startRecording();
    }

    private void handleClient(LocalSocket clientSocket) {
        try (InputStream inputStream = clientSocket.getInputStream()) {
byte[] buffer = new byte[10240];
int bytesRead;
while (isRunning) {
bytesRead = inputStream.read(buffer);
if (bytesRead < 0) {
break;
}
if (bytesRead > 1) {
if (buffer[0] != AUDIO_OUTPUT_PREFIX) {
throw new IOException("got prefix " + buffer[0] + " but wanted " + AUDIO_OUTPUT_PREFIX);
}
audioTrack.write(buffer, 1, bytesRead - 1);
}
}        } catch (IOException e) {
            Log.e(TAG, "Error handling client", e);
        } finally {
            closeQuietly(clientSocket);
        }
    }

    private static void closeQuietly(LocalSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    public void stopServer() {
        try {
            isRunning = false;
            audioExecutor.shutdownNow();
            clientExecutor.shutdownNow();

            if (!audioExecutor.awaitTermination(100, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "AudioExecutor shutdown timed out");
            }
            if (!clientExecutor.awaitTermination(100, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "ClientExecutor shutdown timed out");
            }

            if (serverSocket != null) {
                serverSocket.close();
            }
            if (audioTrack != null) {
                audioTrack.stop();
                audioTrack.release();
            }
            if (audioRecord != null) {
                audioRecord.stop();
                audioRecord.release();
            }
        } catch (InterruptedException | IOException e) {
            Log.e(TAG, "Error shutting down server", e);
        }
    }
}
