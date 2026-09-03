package com.cloudwebrtc.webrtc.audio;

import android.media.AudioRecord;
import android.media.audiofx.AutomaticGainControl;
import android.util.Log;

import org.webrtc.audio.JavaAudioDeviceModule;

import java.lang.reflect.Field;

// Schaltet die Hardware-AutomaticGainControl (AGC) der Aufnahme-Session ab, sobald WebRTC die
// Aufnahme startet. Hintergrund: Auf manchen Geräten (z. B. Samsung) dämpft die Pegelregelung des
// VOICE_COMMUNICATION-Pfads leise Sprecher so stark, dass die Gegenstelle sie kaum hört. Der
// bisherige Ausweg (bypassVoiceProcessing) nahm dafür den kompletten Sprachpfad heraus – inklusive
// Hardware-AEC und HAL-Echounterdrückung – und erzeugte Echo bei der Gegenstelle. Hier bleibt der
// VOICE_COMMUNICATION-Pfad samt AEC erhalten, nur der AGC-Effekt der Session wird deaktiviert;
// die Pegelanhebung übernimmt dann WebRTCs Software-AGC.
//
// WebRTCs eigene WebRtcAudioEffects kennt nur AEC und NS, deshalb wird die AudioRecord-Session-ID
// per Reflection aus JavaAudioDeviceModule.audioInput.audioRecord gelesen. WebRtcAudioRecord ist
// paketprivat, daher läuft der gesamte Zugriff über Reflection (ProGuard-Keep für org.webrtc.** in
// proguard-rules.pro). Schlägt die Reflection fehl, bleibt die Aufnahme unverändert – es wird nur
// geloggt.
public class HardwareAgcController implements JavaAudioDeviceModule.AudioRecordStateCallback {
    private static final String TAG = "HardwareAgcController";

    private JavaAudioDeviceModule audioDeviceModule;
    private AutomaticGainControl agc;

    // Verknüpft den Controller mit dem fertig gebauten ADM. Muss nach createAudioDeviceModule()
    // aufgerufen werden, weil der Builder das ADM erst dann erzeugt.
    // @param adm Das JavaAudioDeviceModule, dessen Aufnahme überwacht wird.
    public void attach(JavaAudioDeviceModule adm) {
        this.audioDeviceModule = adm;
    }

    @Override
    public void onWebRtcAudioRecordStart() {
        releaseAgc();
        Integer sessionId = resolveAudioSessionId();
        if (sessionId == null) {
            Log.w(TAG, "AudioRecord-Session nicht ermittelbar - Hardware-AGC bleibt unverändert");
            return;
        }
        if (!AutomaticGainControl.isAvailable()) {
            Log.i(TAG, "AutomaticGainControl auf diesem Gerät nicht verfügbar (Session " + sessionId + ")");
            return;
        }
        try {
            agc = AutomaticGainControl.create(sessionId);
            if (agc == null) {
                Log.w(TAG, "AutomaticGainControl.create() lieferte null (Session " + sessionId + ")");
                return;
            }
            boolean wasEnabled = agc.getEnabled();
            int status = agc.setEnabled(false);
            Log.i(TAG, "Hardware-AGC deaktiviert: session=" + sessionId + " vorher=" + wasEnabled
                    + " status=" + status + " jetzt=" + agc.getEnabled());
        } catch (RuntimeException e) {
            Log.w(TAG, "Hardware-AGC konnte nicht deaktiviert werden: " + e);
            releaseAgc();
        }
    }

    @Override
    public void onWebRtcAudioRecordStop() {
        releaseAgc();
    }

    // Liest die Session-ID des aktiven AudioRecord aus dem WebRtcAudioRecord des ADM.
    // @return Session-ID oder null, wenn kein AudioRecord aktiv ist oder die Reflection scheitert.
    private Integer resolveAudioSessionId() {
        if (audioDeviceModule == null) {
            return null;
        }
        try {
            Object input = JavaAudioDeviceModule.class.getField("audioInput").get(audioDeviceModule);
            if (input == null) {
                return null;
            }
            Field field = input.getClass().getDeclaredField("audioRecord");
            field.setAccessible(true);
            Object record = field.get(input);
            if (!(record instanceof AudioRecord)) {
                return null;
            }
            return ((AudioRecord) record).getAudioSessionId();
        } catch (NoSuchFieldException | IllegalAccessException | RuntimeException e) {
            Log.w(TAG, "Reflection auf audioInput.audioRecord fehlgeschlagen: " + e);
            return null;
        }
    }

    // Gibt den AGC-Effekt frei; die Session läuft danach mit dem Systemstandard weiter.
    private void releaseAgc() {
        if (agc != null) {
            try {
                agc.release();
            } catch (RuntimeException ignored) {
            }
            agc = null;
        }
    }
}
