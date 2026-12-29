package com.wearos.ancsbridge.diagnostics

/** 只看連線與嘗試連線，不含等待中的廣播。畫面上的「連線紀錄」會列出廣播，所以這個只給測試用。 */
val DiagnosticsState.connectionLog: List<DiagnosticEntry>
    get() = log.filter { it.event != DiagnosticEvent.ADVERTISING && it.event != DiagnosticEvent.ADVERTISING_AGAIN }
