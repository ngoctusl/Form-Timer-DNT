import 'dart:async';
import 'dart:convert';
import 'dart:ui';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'app_version.dart';
import 'models/form_models.dart';
import 'services/native_bridge.dart';
import 'services/app_update_service.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  FlutterError.onError = (details) {
    FlutterError.presentError(details);
    final raw = '${details.exceptionAsString()}\n${details.stack?.toString() ?? ''}';
    NativeBridge.logSystemEvent(
      level: 'ERROR',
      source: 'FlutterUI',
      title: 'Lỗi giao diện Flutter',
      detail: raw.length > 500 ? raw.substring(0, 500) : raw,
    );
  };
  PlatformDispatcher.instance.onError = (error, stack) {
    final raw = '$error\n$stack';
    NativeBridge.logSystemEvent(
      level: 'ERROR',
      source: 'DartRuntime',
      title: 'Lỗi hệ thống chưa xử lý',
      detail: raw.length > 600 ? raw.substring(0, 600) : raw,
    );
    return true;
  };
  runApp(const AutoFormApp());
}

class AutoFormApp extends StatelessWidget {
  const AutoFormApp({super.key});

  @override
  Widget build(BuildContext context) {
    const primary = Color(0xFF0F766E);
    return MaterialApp(
      title: 'Form Timer - DNT',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: primary,
          brightness: Brightness.light,
        ),
        scaffoldBackgroundColor: const Color(0xFFF4F7F8),
        useMaterial3: true,
        cardTheme: CardTheme(
          color: Colors.white,
          elevation: 0,
          margin: EdgeInsets.zero,
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(16),
            side: const BorderSide(color: Color(0xFFE2E8F0)),
          ),
        ),
        inputDecorationTheme: InputDecorationTheme(
          filled: true,
          fillColor: const Color(0xFFF8FAFC),
          isDense: true,
          contentPadding:
              const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
          border: OutlineInputBorder(
            borderRadius: BorderRadius.circular(12),
            borderSide: const BorderSide(color: Color(0xFFCBD5E1)),
          ),
          enabledBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(12),
            borderSide: const BorderSide(color: Color(0xFFCBD5E1)),
          ),
          focusedBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(12),
            borderSide: const BorderSide(color: primary, width: 1.6),
          ),
        ),
      ),
      home: const HomeScreen(),
    );
  }
}

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  int _tabIndex = 0;
  int _formReloadNonce = 0;
  FormConfig _config = FormConfig.defaultMuongBamForm();
  List<ScheduleItem> _schedules = ScheduleItem.defaultSchedules();
  VoiceSettings _voice = VoiceSettings();
  List<Map<String, String>> _viVoices = [];
  List<SubmitLog> _logs = [];
  List<SystemEvent> _events = [];
  String _eventFilter = 'ALL';
  String _nextRunSummary = '';
  bool _googleLoggedIn = false;
  String _googleEmail = '';
  Map<String, dynamic> _deviceInfo = {};
  Map<String, bool> _perms = {
    'exactAlarm': false,
    'ignoreBattery': false,
    'notifications': false,
  };
  bool _busy = false;
  bool _checkedStartupPerms = false;
  bool _autoDownloadUpdate = true;
  bool _promptedUpdateDialog = false;

  Timer? _configDebounce;
  Timer? _voiceDebounce;

  final TextEditingController _urlController = TextEditingController();
  final TextEditingController _successMsgController = TextEditingController();
  final TextEditingController _failMsgController = TextEditingController();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _loadAll();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _configDebounce?.cancel();
    _voiceDebounce?.cancel();
    _urlController.dispose();
    _successMsgController.dispose();
    _failMsgController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshSystemState();
    } else if (state == AppLifecycleState.inactive ||
        state == AppLifecycleState.paused) {
      if (_configDebounce?.isActive == true) {
        _configDebounce?.cancel();
        _saveConfigOnly();
      }
      if (_voiceDebounce?.isActive == true) {
        _voiceDebounce?.cancel();
        _saveVoiceOnly();
      }
    }
  }

  Future<void> _loadAll() async {
    final prefs = await SharedPreferences.getInstance();
    final cfgRaw = prefs.getString('ui_form_config');
    if (cfgRaw != null) {
      _config = FormConfig.fromJson(jsonDecode(cfgRaw));
    }
    final schRaw = prefs.getString('ui_schedules');
    if (schRaw != null) {
      final list = jsonDecode(schRaw) as List;
      _schedules = list
          .map((e) => ScheduleItem.fromJson(Map<String, dynamic>.from(e)))
          .toList();
    }
    final voiceRaw = prefs.getString('ui_voice_settings');
    if (voiceRaw != null) {
      _voice = VoiceSettings.fromJson(jsonDecode(voiceRaw));
    }
    _autoDownloadUpdate = await AppUpdateService.instance.getAutoDownloadEnabled();
    _urlController.text = _config.formUrl;
    _successMsgController.text = _voice.successMessage;
    _failMsgController.text = _voice.failureMessage;

    await _saveConfigOnly();
    await _saveVoiceOnly();
    await _saveSchedulesOnly();
    await _refreshSystemState();
    await _loadVoices();
    if (mounted) {
      setState(() {
        _formReloadNonce++;
      });
      _promptMissingPermissionsOnce();
      _checkAndAutoDownloadUpdate(manual: false);
    }
  }

  Future<void> _setAutoDownloadUpdate(bool val) async {
    setState(() => _autoDownloadUpdate = val);
    await AppUpdateService.instance.setAutoDownloadEnabled(val);
    final st = AppUpdateService.instance.state.value;
    if (val && st.phase == AppUpdatePhase.available) {
      AppUpdateService.instance.startDownload();
    }
  }

  Future<void> _checkAndAutoDownloadUpdate({required bool manual}) async {
    final st = await AppUpdateService.instance.checkForUpdate(
      autoDownloadIfEnabled: !manual,
    );
    if (!mounted) return;
    if (st.hasUpdate) {
      if (manual) {
        _showUpdateDialog();
      } else if (st.isReady && !_promptedUpdateDialog) {
        _promptedUpdateDialog = true;
        _showUpdateDialog();
      }
    } else if (manual) {
      if (st.errorMessage.isNotEmpty) {
        _snack('Không kiểm tra được bản cập nhật lúc này.', error: true);
      } else {
        _snack('Bạn đang ở phiên bản mới nhất (v${AppVersion.version}).');
      }
    }
  }

  Future<void> _triggerInstallUpdate() async {
    final status = await AppUpdateService.instance.installReadyApk();
    if (!mounted) return;
    if (status == 'NEED_INSTALL_PERMISSION') {
      _snack('Hãy bật quyền "Cho phép cài đặt từ nguồn này", rồi quay lại ấn Cài đặt ngay.');
    } else if (status == 'DOWNLOAD_FAILED') {
      _snack('Không tải được tệp cập nhật. Vui lòng thử lại.', error: true);
    } else if (status != 'LAUNCHED') {
      _snack('Không mở được trình cài đặt ($status).', error: true);
    }
  }

  void _showUpdateDialog() {
    if (!mounted) return;
    showDialog(
      context: context,
      barrierDismissible: true,
      builder: (ctx) => ValueListenableBuilder<AppUpdateDownloadState>(
        valueListenable: AppUpdateService.instance.state,
        builder: (context, st, _) {
          final isDownloading = st.isBusy;
          final isReady = st.isReady;
          final isError = st.phase == AppUpdatePhase.error;
          final notes = st.releaseNotes.isNotEmpty
              ? st.releaseNotes
              : 'Cải thiện hiệu năng, độ ổn định và giữ nguyên toàn bộ dữ liệu đã lưu.';
          return AlertDialog(
            title: Row(
              children: [
                Icon(
                  isReady
                      ? Icons.system_update_rounded
                      : Icons.cloud_download_rounded,
                  color: const Color(0xFF0F766E),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    isReady
                        ? 'Sẵn sàng cài đặt v${st.latestVersion}'
                        : 'Phiên bản mới v${st.latestVersion}',
                    style: const TextStyle(fontSize: 16.5),
                  ),
                ),
              ],
            ),
            content: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Hiện tại: v${AppVersion.version}  ->  Mới nhất: v${st.latestVersion}',
                    style: TextStyle(
                      fontSize: 12.5,
                      color: Colors.grey.shade700,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  const SizedBox(height: 10),
                  Container(
                    width: double.infinity,
                    padding: const EdgeInsets.all(10),
                    decoration: BoxDecoration(
                      color: const Color(0xFFF8FAFC),
                      borderRadius: BorderRadius.circular(10),
                      border: Border.all(color: const Color(0xFFE2E8F0)),
                    ),
                    child: Text(
                      notes,
                      style: const TextStyle(fontSize: 13, height: 1.4),
                    ),
                  ),
                  if (isDownloading) ...[
                    const SizedBox(height: 14),
                    LinearProgressIndicator(
                      value: st.progressValue,
                      minHeight: 7,
                      borderRadius: BorderRadius.circular(6),
                    ),
                    const SizedBox(height: 6),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        Expanded(
                          child: Text(
                            st.statusMessage.isNotEmpty
                                ? st.statusMessage
                                : 'Đang tải xuống...',
                            style: const TextStyle(fontSize: 12),
                          ),
                        ),
                        if (st.totalBytes > 0)
                          Text(
                            '${AppUpdateService.formatBytes(st.downloadedBytes)} / ${AppUpdateService.formatBytes(st.totalBytes)}',
                            style: const TextStyle(
                              fontSize: 12,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                      ],
                    ),
                  ] else if (isReady) ...[
                    const SizedBox(height: 12),
                    Row(
                      children: [
                        Icon(Icons.verified_rounded,
                            size: 18, color: Colors.green.shade700),
                        const SizedBox(width: 6),
                        const Expanded(
                          child: Text(
                            'Đã tải xong & xác thực toàn vẹn APK. Ấn Cài đặt ngay để cập nhật.',
                            style: TextStyle(
                              fontSize: 12.5,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ] else if (isError) ...[
                    const SizedBox(height: 12),
                    Text(
                      'Lỗi: ${st.errorMessage}',
                      style: TextStyle(
                        fontSize: 12.5,
                        color: Colors.red.shade700,
                      ),
                    ),
                  ],
                ],
              ),
            ),
            actions: [
              if (isDownloading)
                TextButton(
                  onPressed: () => Navigator.pop(ctx),
                  child: const Text('Thu gọn'),
                )
              else ...[
                TextButton(
                  onPressed: () => Navigator.pop(ctx),
                  child: const Text('Để sau'),
                ),
                if (isReady)
                  FilledButton.icon(
                    onPressed: () {
                      Navigator.pop(ctx);
                      _triggerInstallUpdate();
                    },
                    icon: const Icon(Icons.install_mobile_rounded, size: 18),
                    label: const Text('Cài đặt ngay'),
                  )
                else
                  FilledButton.icon(
                    onPressed: () {
                      AppUpdateService.instance.startDownload();
                    },
                    icon: const Icon(Icons.download_rounded, size: 18),
                    label: Text(isError ? 'Thử lại' : 'Tải & Cập nhật'),
                  ),
              ],
            ],
          );
        },
      ),
    );
  }

  Future<void> _loadVoices() async {
    try {
      final list = await NativeBridge.listVietnameseVoices();
      if (mounted) {
        setState(() => _viVoices = list);
      }
    } catch (e) {
      await NativeBridge.logSystemEvent(
        level: 'ERROR',
        source: 'UI',
        title: 'Lỗi tải danh sách giọng tiếng Việt',
        detail: e.toString(),
      );
    }
  }

  Future<void> _saveConfigOnly() async {
    _configDebounce?.cancel();
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString('ui_form_config', jsonEncode(_config.toJson()));
    try {
      await NativeBridge.saveConfig(_config);
    } catch (e) {
      await NativeBridge.logSystemEvent(
        level: 'ERROR',
        source: 'NativeSync',
        title: 'Lỗi lưu cấu hình biểu mẫu',
        detail: e.toString(),
      );
    }
  }

  void _saveConfigDebounced() {
    _configDebounce?.cancel();
    _configDebounce = Timer(const Duration(milliseconds: 500), _saveConfigOnly);
  }

  Future<void> _saveVoiceOnly() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString('ui_voice_settings', jsonEncode(_voice.toJson()));
    try {
      await NativeBridge.saveVoiceSettings(_voice);
    } catch (e) {
      await NativeBridge.logSystemEvent(
        level: 'ERROR',
        source: 'NativeSync',
        title: 'Lỗi lưu cấu hình giọng đọc TTS',
        detail: e.toString(),
      );
    }
  }

  void _saveVoiceDebounced() {
    _voiceDebounce?.cancel();
    _voiceDebounce = Timer(const Duration(milliseconds: 500), _saveVoiceOnly);
  }

  Future<void> _saveSchedulesOnly() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(
        'ui_schedules', jsonEncode(_schedules.map((e) => e.toJson()).toList()));
    try {
      await NativeBridge.saveSchedules(_schedules);
      final next = await NativeBridge.getNextRunSummary();
      if (mounted) setState(() => _nextRunSummary = next);
    } catch (e) {
      await NativeBridge.logSystemEvent(
        level: 'ERROR',
        source: 'NativeSync',
        title: 'Lỗi lưu lịch chạy ngầm',
        detail: e.toString(),
      );
    }
  }

  Future<void> _refreshSystemState() async {
    try {
      final logs = await NativeBridge.getLogs();
      final events = await NativeBridge.getSystemEvents();
      final perms = await NativeBridge.getPermissionStatus();
      final deviceInfo = await NativeBridge.getDeviceInfo();
      final acctInfo = await NativeBridge.getGoogleAccountInfo();
      final nextRun = await NativeBridge.getNextRunSummary();
      if (mounted) {
        setState(() {
          _logs = logs;
          _events = events;
          _perms = perms;
          _deviceInfo = deviceInfo;
          _googleLoggedIn = acctInfo['loggedIn'] == true;
          _googleEmail = (acctInfo['email'] ?? '').toString();
          _nextRunSummary = nextRun;
        });
      }
    } catch (_) {}
  }

  bool get _hasMissingCorePermissions =>
      _perms['notifications'] != true ||
      _perms['exactAlarm'] != true ||
      _perms['ignoreBattery'] != true;

  int get _grantedCorePermCount =>
      (_perms['notifications'] == true ? 1 : 0) +
      (_perms['exactAlarm'] == true ? 1 : 0) +
      (_perms['ignoreBattery'] == true ? 1 : 0);

  int get _errorEventCount =>
      _events.where((e) => e.level == 'ERROR').length;

  void _promptMissingPermissionsOnce() {
    if (_checkedStartupPerms || !_hasMissingCorePermissions) return;
    _checkedStartupPerms = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      showDialog(
        context: context,
        builder: (_) => AlertDialog(
          icon: const Icon(Icons.security_update_good,
              color: Color(0xFF0F766E), size: 36),
          title: const Text('Cấp quyền bắt buộc để gửi đúng giờ'),
          content: const Text(
            'Vì việc nộp biểu mẫu đúng khung giờ cực kỳ quan trọng, Form Timer - DNT cần bạn cấp đủ quyền Báo thức chính xác, Không hạn chế pin và Thông báo để chạy chuẩn xác kể cả khi khóa màn hình.',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('Để sau'),
            ),
            FilledButton(
              onPressed: () async {
                Navigator.pop(context);
                if (_perms['notifications'] != true) {
                  await NativeBridge.requestNotificationPermission();
                }
                if (_perms['exactAlarm'] != true) {
                  await NativeBridge.openExactAlarmSettings();
                }
                if (_perms['ignoreBattery'] != true) {
                  await NativeBridge.requestIgnoreBattery();
                }
                setState(() => _tabIndex = 3);
              },
              child: const Text('Cấp quyền ngay'),
            ),
          ],
        ),
      );
    });
  }

  void _snack(String msg, {bool error = false}) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        behavior: SnackBarBehavior.floating,
        content: Text(msg),
        backgroundColor: error ? Colors.red.shade700 : const Color(0xFF0F766E),
      ),
    );
  }

  Future<void> _parseNewFormUrl() async {
    final url = _urlController.text.trim();
    if (url.isEmpty) return;
    setState(() => _busy = true);
    try {
      final parsed = await NativeBridge.parseForm(url);
      for (final nf in parsed.fields) {
        for (final old in _config.fields) {
          if (old.entryId == nf.entryId || old.title == nf.title) {
            if (nf.options.isEmpty || nf.options.contains(old.value)) {
              nf.value = old.value;
            }
          }
        }
      }
      setState(() {
        _config = parsed;
        _formReloadNonce++;
      });
      await _saveConfigOnly();
      await _refreshSystemState();
      _snack('Đã tải và giả lập ${parsed.fields.length} câu hỏi sang tab Biểu mẫu.');
    } catch (e) {
      await _refreshSystemState();
      _snack('Lỗi tải Form: $e', error: true);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _checkFormOnline() async {
    setState(() => _busy = true);
    try {
      final res = await NativeBridge.checkForm(_config.formUrl);
      await _refreshSystemState();
      final status = res['status']?.toString() ?? 'UNKNOWN';
      final msg = res['message']?.toString() ?? '';
      final liveTitle = res['title']?.toString() ?? '';
      if (!mounted) return;
      showDialog(
        context: context,
        builder: (_) => AlertDialog(
          title: Text(status == 'OPEN'
              ? 'Form đang MỞ ✓'
              : 'Trạng thái Form ($status)'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if (liveTitle.isNotEmpty) ...[
                const Text('Tiêu đề hiện tại trên Server:',
                    style: TextStyle(fontWeight: FontWeight.bold)),
                const SizedBox(height: 4),
                Text(liveTitle),
                const SizedBox(height: 12),
              ],
              Text(msg),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('Đóng'),
            ),
          ],
        ),
      );
    } catch (e) {
      await _refreshSystemState();
      _snack('Lỗi kiểm tra: $e', error: true);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _confirmAndSubmitNow() async {
    if (!_config.isReadyToSubmit) {
      _snack('Bạn chưa điền đủ các câu hỏi bắt buộc (*)!', error: true);
      return;
    }
    final confirm = await showDialog<bool>(
      context: context,
      builder: (_) => AlertDialog(
        title: const Text('Xác nhận gửi Form ngay?'),
        content: const Text(
            'Hành động này sẽ gửi dữ liệu THẬT lên máy chủ Google Forms, kiểm tra phản hồi xác nhận và phát thông báo tiếng Việt (nếu đang bật).'),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('Hủy')),
          FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('Gửi ngay')),
        ],
      ),
    );
    if (confirm != true) return;

    setState(() => _busy = true);
    try {
      await _saveConfigOnly();
      await _saveVoiceOnly();
      final res = await NativeBridge.submitNow(_config,
          label: 'Gửi thủ công', announce: _voice.enabled);
      await _refreshSystemState();
      if (!mounted) return;
      final ok = res.status == 'CONFIRMED';
      showDialog(
        context: context,
        builder: (_) => AlertDialog(
          title: Text(
            ok ? 'SERVER ĐÃ NHẬN ✓' : 'CHƯA XÁC NHẬN (${res.status})',
            style: TextStyle(color: ok ? Colors.green.shade800 : Colors.red),
          ),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('Thời gian: ${res.timestamp}'),
              Text('HTTP Status: ${res.httpCode}'),
              const SizedBox(height: 8),
              Text(res.serverMessage,
                  style: const TextStyle(fontWeight: FontWeight.w600)),
              if (res.htmlSnippet.isNotEmpty) ...[
                const SizedBox(height: 8),
                const Text('Nội dung xác thực từ máy chủ:',
                    style: TextStyle(fontSize: 12, color: Colors.grey)),
                Text(res.htmlSnippet, style: const TextStyle(fontSize: 12)),
              ],
            ],
          ),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('Đóng')),
          ],
        ),
      );
    } catch (e) {
      await _refreshSystemState();
      _snack('Lỗi khi gửi: $e', error: true);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final pages = [
      _buildFormSimulatorTab(),
      _buildLogsTab(),
      _buildNotificationsTab(),
      _buildSettingsTab(),
    ];

    return Scaffold(
      appBar: AppBar(
        backgroundColor: Colors.white,
        surfaceTintColor: Colors.white,
        titleSpacing: 16,
        title: Row(
          children: [
            Container(
              width: 34,
              height: 34,
              decoration: BoxDecoration(
                color: const Color(0xFF0F766E),
                borderRadius: BorderRadius.circular(10),
              ),
              child: const Icon(Icons.fact_check_rounded,
                  color: Colors.white, size: 20),
            ),
            const SizedBox(width: 10),
            const Text('Form Timer - DNT',
                style: TextStyle(fontWeight: FontWeight.bold, fontSize: 18)),
            const SizedBox(width: 8),
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
              decoration: BoxDecoration(
                color: const Color(0xFFCCFBF1),
                borderRadius: BorderRadius.circular(20),
              ),
              child: const Text(
                AppVersion.version,
                style: TextStyle(
                  fontSize: 11,
                  fontWeight: FontWeight.w700,
                  color: Color(0xFF0F766E),
                ),
              ),
            ),
          ],
        ),
        actions: [
          if (_busy)
            const Padding(
              padding: EdgeInsets.only(right: 16),
              child: SizedBox(
                  width: 20,
                  height: 20,
                  child: CircularProgressIndicator(strokeWidth: 2)),
            ),
        ],
      ),
      body: Column(
        children: [
          ValueListenableBuilder<AppUpdateDownloadState>(
            valueListenable: AppUpdateService.instance.state,
            builder: (context, st, _) {
              if (!st.hasUpdate) return const SizedBox.shrink();
              final ready = st.isReady;
              final busy = st.isBusy;
              final pctText = (st.percent >= 0 && st.percent <= 100)
                  ? ' (${st.percent}%)'
                  : '';
              return InkWell(
                onTap: _showUpdateDialog,
                child: Container(
                  width: double.infinity,
                  padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                  color: ready
                      ? const Color(0xFFDCFCE7)
                      : const Color(0xFFE0F2FE),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Row(
                        children: [
                          Icon(
                            ready
                                ? Icons.system_update_rounded
                                : Icons.downloading_rounded,
                            size: 18,
                            color: ready
                                ? const Color(0xFF15803D)
                                : const Color(0xFF0369A1),
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              busy
                                  ? 'Đang tải bản cập nhật v${st.latestVersion}$pctText...'
                                  : ready
                                      ? 'Đã tải xong v${st.latestVersion} — Ấn Cập nhật để cài đặt'
                                      : 'Có phiên bản mới v${st.latestVersion}',
                              style: TextStyle(
                                fontSize: 12.5,
                                fontWeight: FontWeight.w600,
                                color: ready
                                    ? const Color(0xFF166534)
                                    : const Color(0xFF075985),
                              ),
                            ),
                          ),
                          if (!busy) ...[
                            const SizedBox(width: 8),
                            FilledButton(
                              onPressed: ready
                                  ? _triggerInstallUpdate
                                  : _showUpdateDialog,
                              style: FilledButton.styleFrom(
                                backgroundColor: ready
                                    ? const Color(0xFF15803D)
                                    : const Color(0xFF0369A1),
                                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                                minimumSize: const Size(0, 32),
                                tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                              ),
                              child: Text(
                                ready ? 'Cập nhật' : 'Xem',
                                style: const TextStyle(fontSize: 12, fontWeight: FontWeight.bold),
                              ),
                            ),
                          ],
                        ],
                      ),
                      if (busy) ...[
                        const SizedBox(height: 6),
                        LinearProgressIndicator(
                          value: st.progressValue,
                          minHeight: 4,
                          borderRadius: BorderRadius.circular(4),
                        ),
                      ],
                    ],
                  ),
                ),
              );
            },
          ),
          Expanded(child: pages[_tabIndex]),
        ],
      ),
      bottomNavigationBar: NavigationBar(
        backgroundColor: Colors.white,
        surfaceTintColor: Colors.white,
        selectedIndex: _tabIndex,
        onDestinationSelected: (i) {
          setState(() => _tabIndex = i);
          _refreshSystemState();
        },
        destinations: [
          const NavigationDestination(
            icon: Icon(Icons.assignment_outlined),
            selectedIcon: Icon(Icons.assignment),
            label: 'Biểu mẫu',
          ),
          const NavigationDestination(
            icon: Icon(Icons.verified_outlined),
            selectedIcon: Icon(Icons.verified),
            label: 'Xác thực',
          ),
          NavigationDestination(
            icon: Badge(
              isLabelVisible: _errorEventCount > 0,
              label: Text('$_errorEventCount'),
              child: const Icon(Icons.notifications_outlined),
            ),
            selectedIcon: const Icon(Icons.notifications),
            label: 'Thông báo',
          ),
          NavigationDestination(
            icon: Badge(
              isLabelVisible: _hasMissingCorePermissions,
              child: const Icon(Icons.settings_outlined),
            ),
            selectedIcon: const Icon(Icons.settings),
            label: 'Cài đặt',
          ),
        ],
      ),
    );
  }

  // TAB 1: GOOGLE FORM SIMULATOR
  Widget _buildFormSimulatorTab() {
    final ready = _config.isReadyToSubmit;
    return Column(
      children: [
        Expanded(
          child: ListView(
            padding: const EdgeInsets.fromLTRB(16, 12, 16, 20),
            children: [
              // Compact Status Strip
              Card(
                color: _hasMissingCorePermissions
                    ? const Color(0xFFFEF2F2)
                    : (_nextRunSummary.isNotEmpty
                        ? const Color(0xFFF0FDFA)
                        : const Color(0xFFF8FAFC)),
                child: InkWell(
                  borderRadius: BorderRadius.circular(16),
                  onTap: () => setState(() => _tabIndex = 3),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(
                        horizontal: 14, vertical: 10),
                    child: Row(
                      children: [
                        Icon(
                          _hasMissingCorePermissions
                              ? Icons.gpp_maybe
                              : (_nextRunSummary.isNotEmpty
                                  ? Icons.alarm_on
                                  : Icons.alarm_off),
                          size: 20,
                          color: _hasMissingCorePermissions
                              ? Colors.red.shade700
                              : (_nextRunSummary.isNotEmpty
                                  ? const Color(0xFF0F766E)
                                  : Colors.grey.shade600),
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                _hasMissingCorePermissions
                                    ? 'Thiếu quyền chạy ngầm ($_grantedCorePermCount/3) — Chạm để cấp'
                                    : (_nextRunSummary.isNotEmpty
                                        ? 'Lịch kế tiếp: $_nextRunSummary'
                                        : 'Chưa bật lịch gửi tự động'),
                                style: TextStyle(
                                  fontWeight: FontWeight.w700,
                                  fontSize: 13,
                                  color: _hasMissingCorePermissions
                                      ? Colors.red.shade800
                                      : Colors.black87,
                                ),
                              ),
                              Text(
                                _hasMissingCorePermissions
                                    ? 'Cần cấp đủ quyền để gửi đúng giờ khi tắt màn hình'
                                    : (_nextRunSummary.isNotEmpty
                                        ? 'Báo thức ưu tiên cao (vượt Doze Mode)'
                                        : 'Chạm để cài đặt khung giờ hàng ngày'),
                                style: TextStyle(
                                    fontSize: 11.5,
                                    color: Colors.grey.shade700),
                              ),
                            ],
                          ),
                        ),
                        const Icon(Icons.chevron_right, size: 18),
                      ],
                    ),
                  ),
                ),
              ),
              const SizedBox(height: 12),

              // Google Form Title Card
              Card(
                clipBehavior: Clip.antiAlias,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Container(height: 6, color: const Color(0xFF0F766E)),
                    Padding(
                      padding: const EdgeInsets.all(14),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Expanded(
                                child: Text(
                                  _config.title,
                                  style: const TextStyle(
                                      fontSize: 15.5,
                                      fontWeight: FontWeight.bold,
                                      height: 1.35),
                                ),
                              ),
                              IconButton(
                                tooltip: 'Kiểm tra Form còn mở không',
                                onPressed: _busy ? null : _checkFormOnline,
                                icon: const Icon(Icons.wifi_find,
                                    color: Color(0xFF0F766E)),
                              ),
                            ],
                          ),
                          const SizedBox(height: 6),
                          Row(
                            children: [
                              Container(
                                padding: const EdgeInsets.symmetric(
                                    horizontal: 8, vertical: 3),
                                decoration: BoxDecoration(
                                  color: ready
                                      ? const Color(0xFFDCFCE7)
                                      : const Color(0xFFFEE2E2),
                                  borderRadius: BorderRadius.circular(20),
                                ),
                                child: Text(
                                  ready
                                      ? 'Đủ ${_config.filledRequiredCount}/${_config.requiredCount} mục bắt buộc ✓'
                                      : 'Thiếu ${_config.requiredCount - _config.filledRequiredCount} mục bắt buộc',
                                  style: TextStyle(
                                    fontSize: 11.5,
                                    fontWeight: FontWeight.w700,
                                    color: ready
                                        ? Colors.green.shade800
                                        : Colors.red.shade800,
                                  ),
                                ),
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 12),

              // Questions
              ..._config.fields.map(_buildSimulatedQuestionCard),
            ],
          ),
        ),

        // Sticky Bottom Action Bar
        Container(
          padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
          decoration: const BoxDecoration(
            color: Colors.white,
            border: Border(top: BorderSide(color: Color(0xFFE2E8F0))),
          ),
          child: Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: _busy
                      ? null
                      : () async {
                          FocusScope.of(context).unfocus();
                          await _saveConfigOnly();
                          await NativeBridge.logSystemEvent(
                            level: 'SUCCESS',
                            source: 'FormUI',
                            title: 'Đã lưu dữ liệu điền biểu mẫu',
                            detail:
                                'Đã đồng bộ ${_config.fields.length} trường xuống dịch vụ chạy ngầm.',
                          );
                          await _refreshSystemState();
                          _snack('Đã lưu dữ liệu điền biểu mẫu.');
                        },
                  icon: const Icon(Icons.save_outlined, size: 18),
                  label: const Text('Lưu'),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                flex: 2,
                child: FilledButton.icon(
                  onPressed: _busy ? null : _confirmAndSubmitNow,
                  icon: const Icon(Icons.send_rounded, size: 18),
                  label: const Text('Gửi biểu mẫu ngay'),
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }

  Widget _buildSimulatedQuestionCard(FormFieldConfig f) {
    final isMissing = f.requiredField && f.value.trim().isEmpty;
    return Card(
      margin: const EdgeInsets.only(bottom: 10),
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(14),
        side: BorderSide(
          color: isMissing ? Colors.red.shade300 : const Color(0xFFE2E8F0),
        ),
      ),
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (_config.totalPages > 1)
              Padding(
                padding: const EdgeInsets.only(bottom: 6),
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                  decoration: BoxDecoration(
                    color: const Color(0xFFE0F2FE),
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: Text(
                    'Trang ${f.pageIndex + 1} / ${_config.totalPages}',
                    style: const TextStyle(
                      fontSize: 10,
                      fontWeight: FontWeight.w700,
                      color: Color(0xFF0369A1),
                    ),
                  ),
                ),
              ),
            RichText(
              text: TextSpan(
                style: const TextStyle(
                  fontSize: 14,
                  fontWeight: FontWeight.w600,
                  color: Color(0xFF0F172A),
                  height: 1.35,
                ),
                children: [
                  TextSpan(text: f.title),
                  if (f.requiredField)
                    const TextSpan(
                      text: ' *',
                      style: TextStyle(color: Colors.red),
                    ),
                ],
              ),
            ),
            const SizedBox(height: 10),
            if (f.type == 2 && f.options.isNotEmpty)
              Column(
                children: f.options
                    .map((o) => RadioListTile<String>(
                          dense: true,
                          visualDensity: VisualDensity.compact,
                          contentPadding: EdgeInsets.zero,
                          title: Text(o, style: const TextStyle(fontSize: 13.5)),
                          value: o,
                          groupValue: f.value,
                          onChanged: (v) {
                            if (v != null) {
                              setState(() => f.value = v);
                              _saveConfigOnly();
                            }
                          },
                        ))
                    .toList(),
              )
            else if (f.type == 4 && f.options.isNotEmpty)
              Column(
                children: f.options.map((o) {
                  final selectedSet = f.value
                      .split('||')
                      .where((s) => s.isNotEmpty)
                      .toSet();
                  return CheckboxListTile(
                    dense: true,
                    visualDensity: VisualDensity.compact,
                    contentPadding: EdgeInsets.zero,
                    title: Text(o, style: const TextStyle(fontSize: 13.5)),
                    value: selectedSet.contains(o),
                    onChanged: (checked) {
                      setState(() {
                        if (checked == true) {
                          selectedSet.add(o);
                        } else {
                          selectedSet.remove(o);
                        }
                        f.value = selectedSet.join('||');
                      });
                      _saveConfigOnly();
                    },
                  );
                }).toList(),
              )
            else if (f.options.isNotEmpty)
              DropdownButtonFormField<String>(
                key: ValueKey('dd_${f.entryId}_${_config.formUrl}_$_formReloadNonce'),
                isExpanded: true,
                value: f.options.contains(f.value) ? f.value : f.options.first,
                items: f.options
                    .map((o) => DropdownMenuItem(
                        value: o,
                        child: Text(o,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(fontSize: 13.5))))
                    .toList(),
                onChanged: (v) {
                  if (v != null) {
                    setState(() => f.value = v);
                    _saveConfigOnly();
                  }
                },
              )
            else
              TextFormField(
                key: ValueKey('${f.entryId}_${_config.formUrl}_$_formReloadNonce'),
                initialValue: f.value,
                maxLines: f.type == 1 ? 3 : 1,
                style: const TextStyle(fontSize: 13.5),
                decoration: InputDecoration(
                  hintText: f.requiredField
                      ? 'Nhập câu trả lời bắt buộc...'
                      : 'Nhập câu trả lời (không bắt buộc)...',
                ),
                onChanged: (v) {
                  setState(() => f.value = v);
                  _saveConfigDebounced();
                },
              ),
          ],
        ),
      ),
    );
  }

  // TAB 2: COMPACT COLLAPSIBLE SETTINGS
  Widget _buildSettingsTab() {
    const dayLabels = ['T2', 'T3', 'T4', 'T5', 'T6', 'T7', 'CN'];
    final activeSchedules = _schedules.where((s) => s.enabled).length;

    return ListView(
      padding: const EdgeInsets.all(14),
      children: [
        // 1. SCHEDULE CARD (Expanded by default)
        _settingsAccordion(
          initiallyExpanded: true,
          icon: Icons.alarm_on,
          iconColor: const Color(0xFF0F766E),
          title: 'Lịch tự động gửi hàng ngày',
          subtitle: activeSchedules > 0
              ? 'Đang bật $activeSchedules khung giờ • ${_nextRunSummary.isNotEmpty ? _nextRunSummary : "Sẵn sàng"}'
              : 'Chưa bật lịch nào',
          children: [
            ..._schedules.map((s) {
              final startStr =
                  '${s.hour.toString().padLeft(2, '0')}:${s.minute.toString().padLeft(2, '0')}';
              final endStr =
                  '${s.endHour.toString().padLeft(2, '0')}:${s.endMinute.toString().padLeft(2, '0')}';
              final timeStr = s.windowMinutes > 0 ? '$startStr → $endStr' : startStr;
              return Container(
                margin: const EdgeInsets.only(bottom: 10),
                padding: const EdgeInsets.all(12),
                decoration: BoxDecoration(
                  color: const Color(0xFFF8FAFC),
                  borderRadius: BorderRadius.circular(12),
                  border: Border.all(color: const Color(0xFFE2E8F0)),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Row(
                                children: [
                                  InkWell(
                                    borderRadius: BorderRadius.circular(8),
                                    onTap: () async {
                                      final picked = await showTimePicker(
                                        context: context,
                                        initialTime: TimeOfDay(hour: s.hour, minute: s.minute),
                                      );
                                      if (picked != null) {
                                        setState(() {
                                          s.hour = picked.hour;
                                          s.minute = picked.minute;
                                          if ((s.endHour * 60 + s.endMinute) < (s.hour * 60 + s.minute)) {
                                            s.endHour = s.hour;
                                            s.endMinute = s.minute;
                                          }
                                        });
                                        await _saveSchedulesOnly();
                                        await _refreshSystemState();
                                      }
                                    },
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                                      decoration: BoxDecoration(
                                        color: const Color(0xFFCCFBF1),
                                        borderRadius: BorderRadius.circular(8),
                                      ),
                                      child: Text(startStr,
                                          style: const TextStyle(
                                              fontSize: 20,
                                              fontWeight: FontWeight.bold,
                                              color: Color(0xFF0F766E))),
                                    ),
                                  ),
                                  const Padding(
                                    padding: EdgeInsets.symmetric(horizontal: 6),
                                    child: Icon(Icons.arrow_forward_rounded, size: 16, color: Colors.grey),
                                  ),
                                  InkWell(
                                    borderRadius: BorderRadius.circular(8),
                                    onTap: () async {
                                      final picked = await showTimePicker(
                                        context: context,
                                        initialTime: TimeOfDay(hour: s.endHour, minute: s.endMinute),
                                      );
                                      if (picked != null) {
                                        final startM = s.hour * 60 + s.minute;
                                        final endM = picked.hour * 60 + picked.minute;
                                        if (endM < startM) {
                                          _snack('Giờ kết thúc phải lớn hơn hoặc bằng giờ bắt đầu.');
                                          return;
                                        }
                                        setState(() {
                                          s.endHour = picked.hour;
                                          s.endMinute = picked.minute;
                                        });
                                        await _saveSchedulesOnly();
                                        await _refreshSystemState();
                                      }
                                    },
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                                      decoration: BoxDecoration(
                                        color: const Color(0xFFE0F2FE),
                                        borderRadius: BorderRadius.circular(8),
                                      ),
                                      child: Text(endStr,
                                          style: const TextStyle(
                                              fontSize: 20,
                                              fontWeight: FontWeight.bold,
                                              color: Color(0xFF0369A1))),
                                    ),
                                  ),
                                ],
                              ),
                              const SizedBox(height: 4),
                              Text(
                                  '${s.label} • ${s.windowLabel}',
                                  style: TextStyle(
                                      fontSize: 12,
                                      color: Colors.grey.shade700)),
                            ],
                          ),
                        ),
                        Switch(
                          value: s.enabled,
                          onChanged: (v) async {
                            setState(() => s.enabled = v);
                            await _saveSchedulesOnly();
                            await _refreshSystemState();
                            _snack(v
                                ? 'Đã bật lịch lúc $timeStr (setAlarmClock).'
                                : 'Đã tắt lịch lúc $timeStr.');
                          },
                        ),
                        IconButton(
                          icon: const Icon(Icons.delete_outline,
                              color: Colors.red, size: 20),
                          onPressed: () async {
                            setState(() => _schedules.remove(s));
                            await _saveSchedulesOnly();
                            await _refreshSystemState();
                          },
                        ),
                      ],
                    ),
                    const SizedBox(height: 6),
                    Wrap(
                      spacing: 5,
                      children: List.generate(7, (idx) {
                        final dayNum = idx + 1;
                        final selected = s.daysOfWeek.contains(dayNum);
                        return FilterChip(
                          visualDensity: VisualDensity.compact,
                          label: Text(dayLabels[idx],
                              style: const TextStyle(fontSize: 12)),
                          selected: selected,
                          onSelected: (val) async {
                            setState(() {
                              if (val) {
                                if (!s.daysOfWeek.contains(dayNum)) {
                                  s.daysOfWeek.add(dayNum);
                                }
                              } else {
                                s.daysOfWeek.remove(dayNum);
                              }
                              s.daysOfWeek.sort();
                            });
                            await _saveSchedulesOnly();
                            await _refreshSystemState();
                          },
                        );
                      }),
                    ),
                  ],
                ),
              );
            }),
            SizedBox(
              width: double.infinity,
              child: FilledButton.tonalIcon(
                onPressed: () async {
                  final newId = DateTime.now().millisecondsSinceEpoch % 100000;
                  setState(() {
                    _schedules.add(ScheduleItem(
                      id: newId,
                      label: 'Lịch hàng ngày #${_schedules.length + 1}',
                      hour: 7,
                      minute: 27,
                      jitterMinutes: 2,
                      daysOfWeek: [1, 2, 3, 4, 5],
                      enabled: true,
                    ));
                  });
                  await _saveSchedulesOnly();
                  await _refreshSystemState();
                },
                icon: const Icon(Icons.add_alarm, size: 18),
                label: const Text('Thêm khung giờ tự động'),
              ),
            ),
          ],
        ),
        const SizedBox(height: 10),

        // 2. PERMISSIONS CARD (Auto-detected per device OEM)
        _settingsAccordion(
          initiallyExpanded: _hasMissingCorePermissions,
          icon: _hasMissingCorePermissions
              ? Icons.gpp_maybe
              : Icons.verified_user,
          iconColor: _hasMissingCorePermissions
              ? Colors.red.shade700
              : Colors.green.shade700,
          title: 'Quyền chạy ngầm & Màn hình khóa',
          subtitle: _hasMissingCorePermissions
              ? 'Còn thiếu quyền cốt lõi ($_grantedCorePermCount/3)!'
              : 'Đã đủ 3/3 quyền cốt lõi ✓ (${_deviceInfo['oemLabel'] ?? 'Android'})',
          children: [
            if ((_deviceInfo['deviceName'] ?? '').toString().isNotEmpty)
              Container(
                width: double.infinity,
                margin: const EdgeInsets.only(bottom: 8),
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                decoration: BoxDecoration(
                  color: const Color(0xFFF0FDFA),
                  borderRadius: BorderRadius.circular(10),
                  border: Border.all(color: const Color(0xFF99F6E4)),
                ),
                child: Row(
                  children: [
                    const Icon(Icons.smartphone_rounded, size: 16, color: Color(0xFF0F766E)),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        'Thiết bị: ${_deviceInfo['deviceName']} (${_deviceInfo['oemLabel'] ?? 'Android'})',
                        style: const TextStyle(fontSize: 12, fontWeight: FontWeight.w600, color: Color(0xFF0F766E)),
                      ),
                    ),
                  ],
                ),
              ),
            _permTile(
              title: '1. Quyền gửi Thông báo',
              subtitle: 'Hiển thị kết quả xác thực gửi Form',
              granted: _perms['notifications'] == true,
              onTap: () async {
                await NativeBridge.requestNotificationPermission();
                await _refreshSystemState();
              },
            ),
            const Divider(height: 1),
            _permTile(
              title: '2. Báo thức & Lời nhắc chính xác',
              subtitle: 'Dùng setAlarmClock vượt Doze Mode đúng từng giây',
              granted: _perms['exactAlarm'] == true,
              onTap: () async {
                await NativeBridge.openExactAlarmSettings();
                await _refreshSystemState();
              },
            ),
            const Divider(height: 1),
            _permTile(
              title: '3. Tắt tối ưu pin Android',
              subtitle: 'Cho phép chạy ngầm không bị đóng',
              granted: _perms['ignoreBattery'] == true,
              onTap: () async {
                await NativeBridge.requestIgnoreBattery();
                await _refreshSystemState();
              },
            ),
            const Divider(height: 1),
            ListTile(
              dense: true,
              leading: const Icon(Icons.lock_clock, color: Color(0xFF0F766E)),
              title: const Text('4. Thông báo trên màn hình khóa'),
              subtitle: const Text('Bật "Hiển thị trên màn hình khóa"'),
              trailing: const Icon(Icons.open_in_new, size: 17),
              onTap: () => NativeBridge.openLockScreenNotifSettings(),
            ),
            if (_deviceInfo['hasOemBattery'] == true) ...[
              const Divider(height: 1),
              ListTile(
                dense: true,
                leading: const Icon(Icons.battery_saver, color: Colors.deepOrange),
                title: Text('5. ${_deviceInfo['batteryTitle'] ?? 'Quản lý pin hãng'}'),
                subtitle: Text('${_deviceInfo['batterySubtitle'] ?? 'Chọn Không hạn chế'}'),
                trailing: const Icon(Icons.open_in_new, size: 17),
                onTap: () => NativeBridge.openMiuiBatteryNoRestrict(),
              ),
            ],
            if (_deviceInfo['hasOemAutoStart'] == true) ...[
              const Divider(height: 1),
              ListTile(
                dense: true,
                leading: const Icon(Icons.rocket_launch_outlined, color: Colors.deepOrange),
                title: Text('6. ${_deviceInfo['autoStartTitle'] ?? 'Tự khởi chạy'}'),
                subtitle: Text('${_deviceInfo['autoStartSubtitle'] ?? 'Khôi phục lịch khi bật máy'}'),
                trailing: const Icon(Icons.open_in_new, size: 17),
                onTap: () => NativeBridge.openAutoStartSettings(),
              ),
            ],
          ],
        ),
        const SizedBox(height: 10),

        // 3. FORM LINK CARD
        _settingsAccordion(
          initiallyExpanded: false,
          icon: Icons.link_rounded,
          iconColor: Colors.blue.shade700,
          title: 'Link biểu mẫu Google Form',
          subtitle: 'Dán link mới để tự tải & giả lập lại câu hỏi',
          children: [
            TextField(
              controller: _urlController,
              decoration: const InputDecoration(
                labelText: 'Đường dẫn Google Form (/viewform)',
              ),
            ),
            const SizedBox(height: 10),
            Row(
              children: [
                Expanded(
                  child: FilledButton.icon(
                    onPressed: _busy ? null : _parseNewFormUrl,
                    icon: const Icon(Icons.auto_fix_high, size: 18),
                    label: const Text('Tải & Giả lập'),
                  ),
                ),
                const SizedBox(width: 8),
                OutlinedButton.icon(
                  onPressed: _busy ? null : _checkFormOnline,
                  icon: const Icon(Icons.wifi_find, size: 18),
                  label: const Text('Kiểm tra'),
                ),
              ],
            ),
          ],
        ),
        const SizedBox(height: 10),

        // 4. VIETNAMESE VOICE TTS CARD
        _settingsAccordion(
          initiallyExpanded: false,
          icon: Icons.record_voice_over_rounded,
          iconColor: Colors.purple.shade700,
          title: 'Thông báo giọng nói tiếng Việt',
          subtitle: _voice.enabled
              ? 'Đang bật • Âm lượng ${_voice.volumePercent}% • "${_voice.successMessage}"'
              : 'Đang tắt',
          children: [
            SwitchListTile(
              dense: true,
              contentPadding: EdgeInsets.zero,
              title: const Text('Bật đọc thông báo tiếng Việt',
                  style: TextStyle(fontWeight: FontWeight.w600)),
              value: _voice.enabled,
              onChanged: (v) async {
                setState(() => _voice.enabled = v);
                await _saveVoiceOnly();
              },
            ),
            const SizedBox(height: 8),
            TextField(
              controller: _successMsgController,
              decoration: const InputDecoration(
                labelText: 'Nội dung đọc khi GỬI THÀNH CÔNG',
                hintText: 'Ví dụ: Đã điểm danh thành công',
              ),
              onChanged: (v) {
                _voice.successMessage = v;
                _saveVoiceDebounced();
              },
            ),
            const SizedBox(height: 10),
            TextField(
              controller: _failMsgController,
              decoration: const InputDecoration(
                labelText: 'Nội dung đọc khi GỬI THẤT BẠI',
              ),
              onChanged: (v) {
                _voice.failureMessage = v;
                _saveVoiceDebounced();
              },
            ),
            const SizedBox(height: 10),
            DropdownButtonFormField<String>(
              isExpanded: true,
              value: _viVoices.any((v) => v['name'] == _voice.voiceName)
                  ? _voice.voiceName
                  : '',
              decoration: const InputDecoration(labelText: 'Giọng đọc tiếng Việt'),
              items: [
                const DropdownMenuItem(
                  value: '',
                  child: Text('Mặc định hệ thống (vi-VN)'),
                ),
                ..._viVoices.map((v) => DropdownMenuItem(
                      value: v['name']!,
                      child: Text(v['label']!, overflow: TextOverflow.ellipsis),
                    )),
              ],
              onChanged: (v) async {
                setState(() => _voice.voiceName = v ?? '');
                await _saveVoiceOnly();
              },
            ),
            const SizedBox(height: 10),
            Text('Âm lượng thông báo: ${_voice.volumePercent}%',
                style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 13)),
            Slider(
              value: _voice.volumePercent.toDouble(),
              min: 10,
              max: 100,
              divisions: 18,
              label: '${_voice.volumePercent}%',
              onChanged: (v) => setState(() => _voice.volumePercent = v.round()),
              onChangeEnd: (_) => _saveVoiceOnly(),
            ),
            Text('Tốc độ đọc: ${_voice.speechRate.toStringAsFixed(2)}x',
                style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 13)),
            Slider(
              value: _voice.speechRate,
              min: 0.7,
              max: 1.4,
              divisions: 14,
              label: '${_voice.speechRate.toStringAsFixed(2)}x',
              onChanged: (v) => setState(() => _voice.speechRate = v),
              onChangeEnd: (_) => _saveVoiceOnly(),
            ),
            SwitchListTile(
              dense: true,
              contentPadding: EdgeInsets.zero,
              title: const Text('Trả mức âm lượng về trước lúc thông báo'),
              value: _voice.restoreVolume,
              onChanged: (v) async {
                setState(() => _voice.restoreVolume = v);
                await _saveVoiceOnly();
              },
            ),
            const SizedBox(height: 6),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: () async {
                  await _saveVoiceOnly();
                  await NativeBridge.testVoice(_voice);
                  _snack('Đang phát thử giọng đọc tiếng Việt...');
                },
                icon: const Icon(Icons.volume_up, size: 18),
                label: const Text('Nghe thử thông báo & kiểm tra âm lượng'),
              ),
            ),
          ],
        ),
        const SizedBox(height: 10),

        // 5. GOOGLE ACCOUNT CARD
        _settingsAccordion(
          initiallyExpanded: false,
          icon: _googleLoggedIn
              ? Icons.verified_user
              : Icons.account_circle_outlined,
          iconColor: _googleLoggedIn ? Colors.green.shade700 : Colors.grey.shade700,
          title: 'Tài khoản Google',
          subtitle: _googleLoggedIn
              ? (_googleEmail.isNotEmpty
                  ? 'Đang đăng nhập: $_googleEmail ✓'
                  : 'Đã lưu phiên đăng nhập Google ✓')
              : 'Chưa đăng nhập (chỉ cần nếu Form khóa tài khoản)',
          children: [
            if (_googleLoggedIn)
              Container(
                width: double.infinity,
                margin: const EdgeInsets.only(bottom: 10),
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                decoration: BoxDecoration(
                  color: const Color(0xFFECFDF5),
                  borderRadius: BorderRadius.circular(12),
                  border: Border.all(color: const Color(0xFFA7F3D0)),
                ),
                child: Row(
                  children: [
                    Icon(Icons.check_circle, color: Colors.green.shade700, size: 20),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Text(
                            'Phiên Google đang hoạt động',
                            style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700, color: Color(0xFF065F46)),
                          ),
                          if (_googleEmail.isNotEmpty)
                            Text(
                              _googleEmail,
                              style: const TextStyle(fontSize: 12.5, color: Color(0xFF047857)),
                            ),
                        ],
                      ),
                    ),
                    TextButton(
                      onPressed: () async {
                        await NativeBridge.logoutGoogle();
                        await _refreshSystemState();
                        _snack('Đã đăng xuất phiên Google.');
                      },
                      style: TextButton.styleFrom(foregroundColor: Colors.red.shade700),
                      child: const Text('Đăng xuất'),
                    ),
                  ],
                ),
              ),
            Row(
              children: [
                Expanded(
                  child: FilledButton.tonalIcon(
                    onPressed: () async {
                      await NativeBridge.pickGoogleAccountAndLogin();
                    },
                    icon: const Icon(Icons.account_circle_rounded, size: 18),
                    label: Text(_googleLoggedIn
                        ? 'Đổi tài khoản trên máy'
                        : 'Chọn tài khoản trên máy'),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Row(
              children: [
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: () async {
                      await NativeBridge.openGoogleLogin();
                    },
                    icon: const Icon(Icons.login, size: 16),
                    label: const Text('Đăng nhập tài khoản khác'),
                  ),
                ),
                if (_googleLoggedIn) ...[
                  const SizedBox(width: 8),
                  OutlinedButton(
                    onPressed: () async {
                      await NativeBridge.logoutGoogle();
                      await _refreshSystemState();
                      _snack('Đã đăng xuất phiên Google.');
                    },
                    child: const Text('Đăng xuất'),
                  ),
                ],
              ],
            ),
            const SizedBox(height: 10),
            Container(
              decoration: BoxDecoration(
                color: _config.requiresGoogleLogin
                    ? const Color(0xFFF1F5F9)
                    : const Color(0xFFF0FDFA),
                borderRadius: BorderRadius.circular(12),
                border: Border.all(
                  color: _config.requiresGoogleLogin
                      ? const Color(0xFFCBD5E1)
                      : const Color(0xFF99F6E4),
                ),
              ),
              child: SwitchListTile(
                dense: true,
                contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                title: Text(
                  'Gửi biểu mẫu ẩn danh',
                  style: TextStyle(
                    fontSize: 13.5,
                    fontWeight: FontWeight.w600,
                    color: _config.requiresGoogleLogin
                        ? Colors.grey.shade500
                        : const Color(0xFF0F172A),
                  ),
                ),
                subtitle: Text(
                  _config.requiresGoogleLogin
                      ? 'Biểu mẫu này bắt buộc đăng nhập Google nên không thể bật chế độ ẩn danh.'
                      : 'Không đính kèm phiên đăng nhập Google khi gửi biểu mẫu.',
                  style: TextStyle(
                    fontSize: 11.5,
                    color: _config.requiresGoogleLogin
                        ? Colors.grey.shade500
                        : const Color(0xFF475569),
                  ),
                ),
                value: _config.requiresGoogleLogin ? false : _config.anonymousSubmit,
                onChanged: _config.requiresGoogleLogin
                    ? null
                    : (v) async {
                        setState(() => _config.anonymousSubmit = v);
                        await _saveConfigOnly();
                      },
              ),
            ),
          ],
        ),
        const SizedBox(height: 10),

        // 6. AUTO-UPDATE CARD
        ValueListenableBuilder<AppUpdateDownloadState>(
          valueListenable: AppUpdateService.instance.state,
          builder: (context, st, _) {
            final checking = st.phase == AppUpdatePhase.checking;
            final busy = st.isBusy;
            final ready = st.isReady;
            final hasUpd = st.hasUpdate;
            return _settingsAccordion(
              initiallyExpanded: hasUpd,
              icon: Icons.system_update_rounded,
              iconColor: ready ? Colors.green.shade700 : const Color(0xFF0F766E),
              title: 'Cập nhật ứng dụng',
              subtitle: ready
                  ? 'Đã tải xong v${st.latestVersion} — Sẵn sàng cài đặt'
                  : (busy
                      ? 'Đang tải bản mới v${st.latestVersion}${st.percent >= 0 ? ' (${st.percent}%)' : ''}...'
                      : 'Phiên bản hiện tại: v${AppVersion.version}'),
              children: [
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text(
                    'Tự động tải phiên bản mới',
                    style: TextStyle(fontSize: 13.5, fontWeight: FontWeight.w600),
                  ),
                  subtitle: const Text(
                    'Tự tải sẵn bản cập nhật ở nền và nhắc bạn ấn nút Cập nhật để cài đặt',
                    style: TextStyle(fontSize: 11.5),
                  ),
                  value: _autoDownloadUpdate,
                  onChanged: (v) => _setAutoDownloadUpdate(v),
                ),
                if (busy) ...[
                  const SizedBox(height: 6),
                  LinearProgressIndicator(
                    value: st.progressValue,
                    minHeight: 6,
                    borderRadius: BorderRadius.circular(4),
                  ),
                  const SizedBox(height: 4),
                  Text(
                    st.statusMessage,
                    style: TextStyle(fontSize: 11.5, color: Colors.grey.shade700),
                  ),
                ],
                const SizedBox(height: 8),
                Row(
                  children: [
                    Expanded(
                      child: OutlinedButton.icon(
                        onPressed: checking || busy
                            ? null
                            : () => _checkAndAutoDownloadUpdate(manual: true),
                        icon: checking
                            ? const SizedBox(
                                width: 15,
                                height: 15,
                                child: CircularProgressIndicator(strokeWidth: 2),
                              )
                            : const Icon(Icons.refresh_rounded, size: 17),
                        label: Text(
                          checking ? 'Đang kiểm tra...' : 'Kiểm tra phiên bản mới',
                        ),
                      ),
                    ),
                    if (hasUpd) ...[
                      const SizedBox(width: 8),
                      Expanded(
                        child: FilledButton.icon(
                          onPressed: busy
                              ? _showUpdateDialog
                              : (ready ? _triggerInstallUpdate : _showUpdateDialog),
                          icon: const Icon(Icons.install_mobile_rounded, size: 17),
                          label: Text(
                            ready
                                ? 'Cài đặt ngay'
                                : (busy ? 'Xem tiến trình' : 'Tải v${st.latestVersion}'),
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
              ],
            );
          },
        ),
        const SizedBox(height: 20),
      ],
    );
  }

  Widget _settingsAccordion({
    required bool initiallyExpanded,
    required IconData icon,
    required Color iconColor,
    required String title,
    required String subtitle,
    required List<Widget> children,
  }) {
    return Card(
      clipBehavior: Clip.antiAlias,
      child: Theme(
        data: Theme.of(context).copyWith(dividerColor: Colors.transparent),
        child: ExpansionTile(
          initiallyExpanded: initiallyExpanded,
          leading: CircleAvatar(
            radius: 18,
            backgroundColor: iconColor.withOpacity(0.12),
            child: Icon(icon, color: iconColor, size: 20),
          ),
          title: Text(title,
              style: const TextStyle(fontWeight: FontWeight.bold, fontSize: 14.5)),
          subtitle: Text(subtitle,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(fontSize: 12, color: Colors.grey.shade700)),
          childrenPadding: const EdgeInsets.fromLTRB(14, 0, 14, 14),
          children: children,
        ),
      ),
    );
  }

  Widget _permTile({
    required String title,
    required String subtitle,
    required bool granted,
    required VoidCallback onTap,
  }) {
    return ListTile(
      dense: true,
      leading: Icon(
        granted ? Icons.check_circle : Icons.warning_amber_rounded,
        color: granted ? Colors.green : Colors.orange,
      ),
      title: Text(title),
      subtitle: Text(subtitle),
      trailing: Text(
        granted ? 'Đã cấp' : 'Cấp ngay',
        style: TextStyle(
          fontWeight: FontWeight.bold,
          color: granted ? Colors.green.shade700 : Colors.orange.shade800,
        ),
      ),
      onTap: onTap,
    );
  }

  // TAB 3: VERIFICATION LOGS
  Widget _buildLogsTab() {
    final okCount = _logs.where((l) => l.status == 'CONFIRMED').length;
    final failCount = _logs.length - okCount;

    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
          child: Row(
            children: [
              _statPill('Tổng: ${_logs.length}', Colors.blueGrey),
              const SizedBox(width: 8),
              _statPill('Thành công: $okCount', Colors.green.shade700),
              const SizedBox(width: 8),
              _statPill('Lỗi: $failCount',
                  failCount > 0 ? Colors.red.shade700 : Colors.grey),
              const Spacer(),
              IconButton(
                tooltip: 'Tải lại',
                onPressed: _refreshSystemState,
                icon: const Icon(Icons.refresh, size: 20),
              ),
              if (_logs.isNotEmpty)
                IconButton(
                  tooltip: 'Xóa lịch sử',
                  onPressed: () async {
                    await NativeBridge.clearLogs();
                    _refreshSystemState();
                  },
                  icon: const Icon(Icons.delete_outline,
                      size: 20, color: Colors.red),
                ),
            ],
          ),
        ),
        Expanded(
          child: _logs.isEmpty
              ? const Center(
                  child: Text('Chưa có lịch sử gửi biểu mẫu nào.'),
                )
              : ListView.builder(
                  padding: const EdgeInsets.fromLTRB(14, 0, 14, 16),
                  itemCount: _logs.length,
                  itemBuilder: (_, i) {
                    final log = _logs[i];
                    final ok = log.status == 'CONFIRMED';
                    return Card(
                      margin: const EdgeInsets.only(bottom: 8),
                      child: ListTile(
                        leading: CircleAvatar(
                          backgroundColor: ok
                              ? const Color(0xFFDCFCE7)
                              : const Color(0xFFFEE2E2),
                          child: Icon(
                            ok ? Icons.verified : Icons.error_outline,
                            color: ok ? Colors.green.shade700 : Colors.red,
                          ),
                        ),
                        title: Text(
                          ok
                              ? 'SERVER ĐÃ NHẬN ✓ (HTTP ${log.httpCode})'
                              : '${log.status} (HTTP ${log.httpCode})',
                          style: TextStyle(
                            fontWeight: FontWeight.bold,
                            fontSize: 13.5,
                            color: ok ? Colors.green.shade800 : Colors.red,
                          ),
                        ),
                        subtitle: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('${log.timestamp} • ${log.scheduleLabel}',
                                style: const TextStyle(fontSize: 11.5)),
                            const SizedBox(height: 3),
                            Text(log.serverMessage,
                                style: const TextStyle(fontSize: 12.5)),
                          ],
                        ),
                        isThreeLine: true,
                        onTap: () {
                          showDialog(
                            context: context,
                            builder: (_) => AlertDialog(
                              title: Text(ok
                                  ? 'Biên nhận từ Server Google'
                                  : 'Chi tiết phản hồi (${log.status})'),
                              content: SingleChildScrollView(
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Text('Thời gian: ${log.timestamp}'),
                                    Text('Nguồn: ${log.scheduleLabel}'),
                                    Text('HTTP Code: ${log.httpCode}'),
                                    const SizedBox(height: 8),
                                    Text(log.serverMessage,
                                        style: const TextStyle(
                                            fontWeight: FontWeight.bold)),
                                    if (log.htmlSnippet.isNotEmpty) ...[
                                      const SizedBox(height: 10),
                                      const Text('Trích nội dung phản hồi gốc:',
                                          style: TextStyle(
                                              fontSize: 12, color: Colors.grey)),
                                      const SizedBox(height: 4),
                                      SelectableText(log.htmlSnippet,
                                          style: const TextStyle(fontSize: 12)),
                                    ],
                                  ],
                                ),
                              ),
                              actions: [
                                TextButton(
                                  onPressed: () => Navigator.pop(context),
                                  child: const Text('Đóng'),
                                ),
                              ],
                            ),
                          );
                        },
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }

  Widget _statPill(String text, Color color) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 4),
      decoration: BoxDecoration(
        color: color.withOpacity(0.1),
        borderRadius: BorderRadius.circular(20),
      ),
      child: Text(
        text,
        style:
            TextStyle(fontSize: 11.5, fontWeight: FontWeight.bold, color: color),
      ),
    );
  }

  // TAB 4: SYSTEM NOTIFICATIONS & DIAGNOSTIC ERROR LOGS
  Widget _buildNotificationsTab() {
    final filtered = _eventFilter == 'ALL'
        ? _events
        : _events.where((e) => e.level == _eventFilter).toList();

    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 10, 10, 4),
          child: Row(
            children: [
              const Expanded(
                child: Text('Nhật ký thao tác & lỗi hệ thống',
                    style: TextStyle(fontWeight: FontWeight.bold)),
              ),
              IconButton(
                tooltip: 'Sao chép nhật ký để gửi sửa lỗi',
                icon: const Icon(Icons.copy, size: 20),
                onPressed: filtered.isEmpty
                    ? null
                    : () async {
                        final text = filtered
                            .map((e) =>
                                '[${e.timestamp}] [${e.level}] (${e.source}) ${e.title}${e.detail.isNotEmpty ? '\n  -> ${e.detail}' : ''}')
                            .join('\n');
                        await Clipboard.setData(ClipboardData(
                            text:
                                'Form Timer - DNT ${AppVersion.full} Diagnostics:\n$text'));
                        _snack('Đã sao chép nhật ký hệ thống vào bộ nhớ tạm.');
                      },
              ),
              IconButton(
                tooltip: 'Tải lại',
                icon: const Icon(Icons.refresh, size: 20),
                onPressed: _refreshSystemState,
              ),
              if (_events.isNotEmpty)
                IconButton(
                  tooltip: 'Xóa toàn bộ nhật ký',
                  icon: const Icon(Icons.delete_outline,
                      size: 20, color: Colors.red),
                  onPressed: () async {
                    await NativeBridge.clearSystemEvents();
                    await _refreshSystemState();
                  },
                ),
            ],
          ),
        ),
        SingleChildScrollView(
          scrollDirection: Axis.horizontal,
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 4),
          child: Row(
            children: [
              _filterChip('ALL', 'Tất cả (${_events.length})'),
              const SizedBox(width: 6),
              _filterChip('SUCCESS', 'Thành công'),
              const SizedBox(width: 6),
              _filterChip('WARNING', 'Cảnh báo'),
              const SizedBox(width: 6),
              _filterChip('ERROR', 'Lỗi ($_errorEventCount)'),
            ],
          ),
        ),
        Expanded(
          child: filtered.isEmpty
              ? const Center(
                  child: Text('Chưa có thông báo hoặc lỗi hệ thống nào.'),
                )
              : ListView.builder(
                  padding: const EdgeInsets.all(14),
                  itemCount: filtered.length,
                  itemBuilder: (_, i) {
                    final ev = filtered[i];
                    final Color color;
                    final IconData icon;
                    switch (ev.level) {
                      case 'SUCCESS':
                        color = Colors.green.shade700;
                        icon = Icons.check_circle;
                        break;
                      case 'WARNING':
                        color = Colors.orange.shade800;
                        icon = Icons.warning_amber_rounded;
                        break;
                      case 'ERROR':
                        color = Colors.red.shade700;
                        icon = Icons.bug_report;
                        break;
                      default:
                        color = Colors.blue.shade700;
                        icon = Icons.info_outline;
                    }
                    return Card(
                      margin: const EdgeInsets.only(bottom: 8),
                      child: ListTile(
                        leading: CircleAvatar(
                          radius: 18,
                          backgroundColor: color.withOpacity(0.12),
                          child: Icon(icon, color: color, size: 20),
                        ),
                        title: Text(
                          ev.title,
                          style: TextStyle(
                              fontWeight: FontWeight.w600,
                              fontSize: 13.5,
                              color: color),
                        ),
                        subtitle: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('${ev.timestamp} • ${ev.source}',
                                style: const TextStyle(
                                    fontSize: 11.5, color: Colors.grey)),
                            if (ev.detail.isNotEmpty) ...[
                              const SizedBox(height: 3),
                              Text(
                                ev.detail,
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(fontSize: 12.5),
                              ),
                            ],
                          ],
                        ),
                        onTap: () {
                          showDialog(
                            context: context,
                            builder: (_) => AlertDialog(
                              title: Text('[${ev.level}] ${ev.title}'),
                              content: SingleChildScrollView(
                                child: SelectableText(
                                  'Thời gian: ${ev.timestamp}\nMô-đun: ${ev.source}\n\n${ev.detail.isEmpty ? "(Không có chi tiết thêm)" : ev.detail}',
                                  style: const TextStyle(fontSize: 13),
                                ),
                              ),
                              actions: [
                                TextButton(
                                  onPressed: () async {
                                    await Clipboard.setData(ClipboardData(
                                        text:
                                            '[${ev.timestamp}] [${ev.level}] (${ev.source}) ${ev.title}\n${ev.detail}'));
                                    if (mounted) Navigator.pop(context);
                                    _snack('Đã sao chép chi tiết lỗi.');
                                  },
                                  child: const Text('Sao chép'),
                                ),
                                TextButton(
                                  onPressed: () => Navigator.pop(context),
                                  child: const Text('Đóng'),
                                ),
                              ],
                            ),
                          );
                        },
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }

  Widget _filterChip(String value, String label) {
    return ChoiceChip(
      label: Text(label, style: const TextStyle(fontSize: 12.5)),
      selected: _eventFilter == value,
      onSelected: (_) => setState(() => _eventFilter = value),
    );
  }
}
