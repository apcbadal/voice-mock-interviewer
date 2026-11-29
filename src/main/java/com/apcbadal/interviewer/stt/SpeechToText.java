package com.apcbadal.interviewer.stt;

import java.nio.file.Path;

public interface SpeechToText {

    /** @param wav 16 kHz mono PCM WAV */
    String transcribe(Path wav);
}
