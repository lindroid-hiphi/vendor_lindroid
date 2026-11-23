package org.lindroid.ui;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PowerSocketServer {
    private static final String TAG = "PowerSocketServer";

    public interface PowerActionListener {
        void onPowerAction(String action);
    }

    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private volatile PowerActionListener listener;
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public PowerSocketServer() {
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.POWER_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old power socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.POWER_SOCKET_PATH));
                Os.chmod(Constants.POWER_SOCKET_PATH, 0666);
                Os.listen(socketFd, 4);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "Power server started at " + Constants.POWER_SOCKET_PATH);

                while (isRunning) {
                    try (LocalSocket client = serverSocket.accept();
                         BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream()))) {
                        String line = reader.readLine();
                        if (line != null && !line.trim().isEmpty()) {
                            String action = line.trim();
                            Log.i(TAG, "Received power action over socket: " + action);
                            PowerActionListener cb = listener;
                            if (cb != null) {
                                cb.onPowerAction(action);
                            }
                        }
                    } catch (IOException e) {
                        if (isRunning) {
                            Log.w(TAG, "Power client read error", e);
                        }
                    }
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Power socket server error", e);
                }
            }
        });
    }

    public void setListener(PowerActionListener listener) {
        this.listener = listener;
    }

    public void stopServer() {
        isRunning = false;
        acceptExecutor.shutdownNow();
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
