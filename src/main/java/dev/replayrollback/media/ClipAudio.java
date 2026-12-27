package dev.replayrollback.media;

import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.FloatControl;
import java.io.File;

/**
 * Optional audio playback for ffmpeg-extracted PCM WAV tracks using Java Sound. Every call is
 * defensive: when no audio device/codec is available the viewer simply shows "no sound".
 */
public final class ClipAudio implements AutoCloseable {
    private final Clip clip;
    private final FloatControl gain;
    private boolean started;
    private boolean paused;

    private ClipAudio(Clip clip, FloatControl gain) {
        this.clip = clip;
        this.gain = gain;
    }

    public static ClipAudio open(File wav) {
        if (wav == null || !wav.isFile()) return null;
        try {
            AudioInputStream ais = AudioSystem.getAudioInputStream(wav);
            Clip clip = AudioSystem.getClip();
            clip.open(ais);
            FloatControl gain = null;
            if (clip.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                gain = (FloatControl) clip.getControl(FloatControl.Type.MASTER_GAIN);
            }
            return new ClipAudio(clip, gain);
        } catch (Throwable t) {
            return null;
        }
    }

    public synchronized boolean available() {
        return clip.isOpen();
    }

    public synchronized void setVolume(float volume01) {
        if (gain == null) return;
        try {
            double db = 20.0 * Math.log10(Math.max(0.001, Math.min(1.0, volume01)));
            float clamped = (float) Math.max(gain.getMinimum(), Math.min(gain.getMaximum(), db));
            gain.setValue(clamped);
        } catch (Throwable ignored) {
        }
    }

    public synchronized void setPosition(long ms) {
        try {
            long us = Math.max(0L, Math.min(clip.getMicrosecondLength(), ms * 1000L));
            clip.setMicrosecondPosition(us);
        } catch (Throwable ignored) {
        }
    }

    public synchronized long positionMs() {
        try {
            return clip.getMicrosecondPosition() / 1000L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    public synchronized void play() {
        try {
            if (!started || paused) {
                clip.start();
                started = true;
                paused = false;
            }
        } catch (Throwable ignored) {
        }
    }

    public synchronized void pause() {
        if (started && !paused) {
            try {
                clip.stop();
            } catch (Throwable ignored) {
            }
            paused = true;
        }
    }

    /** Stops playback and repositions the stream for a fresh start at {@code ms}. */
    public synchronized void restartAt(long ms, float volume) {
        try {
            clip.stop();
            started = false;
            paused = false;
            setVolume(volume);
            setPosition(ms);
        } catch (Throwable ignored) {
        }
    }

    public synchronized boolean isPaused() {
        return !started || paused;
    }

    @Override
    public synchronized void close() {
        try {
            clip.stop();
            clip.close();
        } catch (Throwable ignored) {
        }
    }
}
