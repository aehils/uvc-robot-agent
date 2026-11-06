package com.aill.androidserialport;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Reeman's serial class from their SDK. The package name and the native method
 * signatures must stay exactly as they are: libandroid_serial_port.so is bound to them.
 * The native open() sets the baud rate and calls cfmakeraw (seen in the library's symbols).
 *
 * Changed from Reeman's copy: no attempt to `su chmod` the device. The robot's ttyS5 is
 * open to every app [TESTED 2026-11-05]; if that ever changes we want a loud failure.
 */
public class SerialPort {

    /** Don't rename or remove: the native close() reads this field. */
    private FileDescriptor mFd;
    private final FileInputStream mFileInputStream;
    private final FileOutputStream mFileOutputStream;

    static {
        System.loadLibrary("android_serial_port");
    }

    public SerialPort(File device, int baudrate, int flags) throws SecurityException, IOException {
        if (!device.canRead() || !device.canWrite()) {
            throw new SecurityException("no read/write access to " + device);
        }
        mFd = open(device.getAbsolutePath(), baudrate, flags);
        if (mFd == null) {
            throw new IOException("native open() returned null for " + device);
        }
        mFileInputStream = new FileInputStream(mFd);
        mFileOutputStream = new FileOutputStream(mFd);
    }

    private native static FileDescriptor open(String path, int baudrate, int flags);

    public native void close();

    public void tryClose() {
        try { mFileInputStream.close(); } catch (IOException ignored) { }
        try { mFileOutputStream.close(); } catch (IOException ignored) { }
        try { close(); } catch (Exception ignored) { }
    }

    public InputStream getInputStream() { return mFileInputStream; }

    public OutputStream getOutputStream() { return mFileOutputStream; }
}
