import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../app_version.dart';
import 'native_bridge.dart';

enum AppUpdatePhase {
  idle,
  checking,
  available,
  downloading,
  verifying,
  ready,
  error,
}

class AppUpdateDownloadState {
  final AppUpdatePhase phase;
  final String currentVersion;
  final String latestVersion;
  final String downloadUrl;
  final int expectedSize;
  final String expectedSha256;
  final String releaseNotes;
  final String apkPath;
  final int downloadedBytes;
  final int totalBytes;
  final int percent;
  final String statusMessage;
  final String errorMessage;

  const AppUpdateDownloadState({
    this.phase = AppUpdatePhase.idle,
    this.currentVersion = AppVersion.version,
    this.latestVersion = '',
    this.downloadUrl = '',
    this.expectedSize = 0,
    this.expectedSha256 = '',
    this.releaseNotes = '',
    this.apkPath = '',
    this.downloadedBytes = 0,
    this.totalBytes = 0,
    this.percent = -1,
    this.statusMessage = '',
    this.errorMessage = '',
  });

  bool get hasUpdate =>
      latestVersion.isNotEmpty &&
      (phase == AppUpdatePhase.available ||
          phase == AppUpdatePhase.downloading ||
          phase == AppUpdatePhase.verifying ||
          phase == AppUpdatePhase.ready ||
          (phase == AppUpdatePhase.error && downloadUrl.isNotEmpty));

  bool get isBusy =>
      phase == AppUpdatePhase.downloading || phase == AppUpdatePhase.verifying;

  bool get isReady => phase == AppUpdatePhase.ready && apkPath.isNotEmpty;

  double? get progressValue {
    if (percent >= 0 && percent <= 100) return percent / 100.0;
    if (totalBytes > 0 && downloadedBytes >= 0) {
      return (downloadedBytes / totalBytes).clamp(0.0, 1.0);
    }
    return null;
  }

  AppUpdateDownloadState copyWith({
    AppUpdatePhase? phase,
    String? currentVersion,
    String? latestVersion,
    String? downloadUrl,
    int? expectedSize,
    String? expectedSha256,
    String? releaseNotes,
    String? apkPath,
    int? downloadedBytes,
    int? totalBytes,
    int? percent,
    String? statusMessage,
    String? errorMessage,
  }) {
    return AppUpdateDownloadState(
      phase: phase ?? this.phase,
      currentVersion: currentVersion ?? this.currentVersion,
      latestVersion: latestVersion ?? this.latestVersion,
      downloadUrl: downloadUrl ?? this.downloadUrl,
      expectedSize: expectedSize ?? this.expectedSize,
      expectedSha256: expectedSha256 ?? this.expectedSha256,
      releaseNotes: releaseNotes ?? this.releaseNotes,
      apkPath: apkPath ?? this.apkPath,
      downloadedBytes: downloadedBytes ?? this.downloadedBytes,
      totalBytes: totalBytes ?? this.totalBytes,
      percent: percent ?? this.percent,
      statusMessage: statusMessage ?? this.statusMessage,
      errorMessage: errorMessage ?? this.errorMessage,
    );
  }
}

class AppUpdateService {
  AppUpdateService._() {
    NativeBridge.setUpdateProgressHandler(_onNativeProgress);
  }

  static final AppUpdateService instance = AppUpdateService._();

  static const String prefAutoDownloadKey = 'auto_download_update';
  static const String prefAutoDownloadLegacyKey = 'ui_auto_download_update';

  final ValueNotifier<AppUpdateDownloadState> state =
      ValueNotifier<AppUpdateDownloadState>(const AppUpdateDownloadState());

  Future<bool> getAutoDownloadEnabled() async {
    final prefs = await SharedPreferences.getInstance();
    if (prefs.containsKey(prefAutoDownloadKey)) {
      return prefs.getBool(prefAutoDownloadKey) ?? true;
    }
    if (prefs.containsKey(prefAutoDownloadLegacyKey)) {
      final legacy = prefs.getBool(prefAutoDownloadLegacyKey) ?? true;
      await prefs.setBool(prefAutoDownloadKey, legacy);
      return legacy;
    }
    return true;
  }

  Future<void> setAutoDownloadEnabled(bool enabled) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(prefAutoDownloadKey, enabled);
    await prefs.setBool(prefAutoDownloadLegacyKey, enabled);
    await NativeBridge.setAutoDownloadUpdate(enabled);
  }

  static String cleanReleaseNotes(String raw) {
    if (raw.trim().isEmpty) return '';
    final lines = raw.split(RegExp(r'\r?\n'));
    final kept = <String>[];
    for (var line in lines) {
      var s = line.trim();
      if (s.isEmpty) continue;
      final low = s.toLowerCase();
      if (low.contains('tải trực tiếp file cài đặt') ||
          low.contains('full changelog') ||
          low.contains('.apk') ||
          low.startsWith('http://') ||
          low.startsWith('https://')) {
        continue;
      }
      // Strip markdown links [text](url) -> text and raw URLs
      s = s.replaceAllMapped(RegExp(r'\[([^\]]+)\]\(https?://[^)]+\)'), (m) => m.group(1) ?? '');
      s = s.replaceAll(RegExp(r'https?://\S+'), '').trim();
      s = s.replaceAll(RegExp(r'^#+\s*'), '').trim();
      if (s.isNotEmpty) kept.add(s);
    }
    return kept.join('\n');
  }

  void _onNativeProgress(Map<String, dynamic> event) {
    final p = (event['phase'] ?? '').toString();
    final dl = (event['downloadedBytes'] as num?)?.toInt() ?? 0;
    final tot = (event['totalBytes'] as num?)?.toInt() ?? state.value.expectedSize;
    final pct = (event['percent'] as num?)?.toInt() ?? -1;
    final msg = (event['message'] ?? '').toString();

    final cur = state.value;
    if (p == 'downloading') {
      state.value = cur.copyWith(
        phase: AppUpdatePhase.downloading,
        downloadedBytes: dl,
        totalBytes: tot,
        percent: pct,
        statusMessage: msg,
        errorMessage: '',
      );
    } else if (p == 'verifying') {
      state.value = cur.copyWith(
        phase: AppUpdatePhase.verifying,
        downloadedBytes: dl,
        totalBytes: tot,
        percent: 100,
        statusMessage: msg,
        errorMessage: '',
      );
    } else if (p == 'ready') {
      state.value = cur.copyWith(
        phase: AppUpdatePhase.ready,
        downloadedBytes: tot,
        totalBytes: tot,
        percent: 100,
        statusMessage: msg,
        errorMessage: '',
      );
    } else if (p == 'error') {
      state.value = cur.copyWith(
        phase: AppUpdatePhase.error,
        errorMessage: msg,
        statusMessage: msg,
      );
    }
  }

  Future<AppUpdateDownloadState> checkForUpdate({
    bool autoDownloadIfEnabled = true,
  }) async {
    final prev = state.value;
    if (prev.phase == AppUpdatePhase.checking || prev.isBusy) {
      return prev;
    }
    state.value = prev.copyWith(
      phase: AppUpdatePhase.checking,
      statusMessage: 'Đang kiểm tra phiên bản mới...',
      errorMessage: '',
    );
    try {
      final info = await NativeBridge.checkAppUpdate(AppVersion.version);
      final hasUpdate = info['hasUpdate'] == true;
      final latest = (info['latestVersion'] ?? '').toString();
      final dlUrl = (info['downloadUrl'] ?? '').toString();
      final expSize = (info['expectedSize'] as num?)?.toInt() ?? 0;
      final expSha = (info['expectedSha256'] ?? '').toString();
      final notes = cleanReleaseNotes((info['releaseNotes'] ?? '').toString());
      final downloaded = info['downloaded'] == true;
      final apkPath = (info['apkPath'] ?? '').toString();
      final err = (info['error'] ?? '').toString();

      if (err.isNotEmpty && !hasUpdate) {
        state.value = prev.copyWith(
          phase: AppUpdatePhase.idle,
          errorMessage: err,
          statusMessage: '',
        );
        return state.value;
      }

      if (!hasUpdate) {
        state.value = const AppUpdateDownloadState(
          phase: AppUpdatePhase.idle,
          currentVersion: AppVersion.version,
        );
        return state.value;
      }

      if (downloaded && apkPath.isNotEmpty) {
        state.value = AppUpdateDownloadState(
          phase: AppUpdatePhase.ready,
          currentVersion: AppVersion.version,
          latestVersion: latest,
          downloadUrl: dlUrl,
          expectedSize: expSize,
          expectedSha256: expSha,
          releaseNotes: notes,
          apkPath: apkPath,
          downloadedBytes: expSize,
          totalBytes: expSize,
          percent: 100,
          statusMessage: 'Đã tải xong v$latest — Sẵn sàng cài đặt',
        );
        return state.value;
      }

      state.value = AppUpdateDownloadState(
        phase: AppUpdatePhase.available,
        currentVersion: AppVersion.version,
        latestVersion: latest,
        downloadUrl: dlUrl,
        expectedSize: expSize,
        expectedSha256: expSha,
        releaseNotes: notes,
        totalBytes: expSize,
        statusMessage: 'Có phiên bản mới v$latest',
      );

      final autoDl = await getAutoDownloadEnabled();
      if (autoDownloadIfEnabled && autoDl && dlUrl.isNotEmpty) {
        await startDownload();
      }
      return state.value;
    } catch (e) {
      state.value = prev.copyWith(
        phase: AppUpdatePhase.idle,
        errorMessage: e.toString(),
        statusMessage: '',
      );
      return state.value;
    }
  }

  Future<bool> startDownload() async {
    final cur = state.value;
    if (cur.isBusy || cur.downloadUrl.isEmpty || cur.latestVersion.isEmpty) {
      return cur.isReady;
    }
    state.value = cur.copyWith(
      phase: AppUpdatePhase.downloading,
      downloadedBytes: 0,
      totalBytes: cur.expectedSize,
      percent: 0,
      statusMessage: 'Đang tải bản cập nhật v${cur.latestVersion}...',
      errorMessage: '',
    );
    try {
      final res = await NativeBridge.downloadAppUpdate(
        downloadUrl: cur.downloadUrl,
        latestVersion: cur.latestVersion,
        expectedSize: cur.expectedSize,
        expectedSha256: cur.expectedSha256,
      );
      if (res['ok'] == true) {
        final path = (res['apkPath'] ?? '').toString();
        state.value = state.value.copyWith(
          phase: AppUpdatePhase.ready,
          apkPath: path,
          percent: 100,
          statusMessage: 'Đã tải xong v${cur.latestVersion} — Sẵn sàng cài đặt',
          errorMessage: '',
        );
        return true;
      }
      if (res['busy'] == true) {
        return false;
      }
      final err = (res['error'] ?? 'Tải bản cập nhật thất bại').toString();
      state.value = state.value.copyWith(
        phase: AppUpdatePhase.error,
        errorMessage: err,
        statusMessage: err,
      );
      return false;
    } catch (e) {
      state.value = state.value.copyWith(
        phase: AppUpdatePhase.error,
        errorMessage: e.toString(),
        statusMessage: 'Tải bản cập nhật thất bại',
      );
      return false;
    }
  }

  Future<String> installReadyApk() async {
    var cur = state.value;
    if (cur.apkPath.isNotEmpty) {
      final check = await NativeBridge.verifyApkIntegrity(
        apkPath: cur.apkPath,
        expectedSize: cur.expectedSize,
        expectedSha256: cur.expectedSha256,
      );
      if (check['valid'] != true) {
        // File missing or corrupted -> redownload cleanly
        final ok = await startDownload();
        if (!ok) return 'DOWNLOAD_FAILED';
        cur = state.value;
      }
    } else {
      final ok = await startDownload();
      if (!ok) return 'DOWNLOAD_FAILED';
      cur = state.value;
    }
    if (cur.apkPath.isEmpty) return 'FILE_NOT_FOUND';
    return NativeBridge.installAppUpdate(cur.apkPath);
  }

  static String formatBytes(int bytes) {
    if (bytes <= 0) return '0 MB';
    final mb = bytes / (1024 * 1024);
    return '${mb.toStringAsFixed(1)} MB';
  }
}
