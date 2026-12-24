import 'dart:convert';
import 'package:flutter/services.dart';
import '../models/form_models.dart';

class NativeBridge {
  static const _channel = MethodChannel('com.dnt.autoform/native');

  static Future<void> saveConfig(FormConfig config) async {
    await _channel.invokeMethod('saveConfig', {
      'json': jsonEncode(config.toJson()),
    });
  }

  static Future<void> saveSchedules(List<ScheduleItem> schedules) async {
    await _channel.invokeMethod('saveSchedules', {
      'json': jsonEncode(schedules.map((s) => s.toJson()).toList()),
    });
  }

  static Future<String> getNextRunSummary() async {
    return (await _channel.invokeMethod<String>('getNextRunSummary')) ?? '';
  }

  static Future<void> saveVoiceSettings(VoiceSettings voice) async {
    await _channel.invokeMethod('saveVoiceSettings', {
      'json': jsonEncode(voice.toJson()),
    });
  }

  static Future<List<Map<String, String>>> listVietnameseVoices() async {
    final raw = await _channel.invokeMethod<String>('listVietnameseVoices');
    final list = jsonDecode(raw ?? '[]') as List;
    return list
        .map((e) => {
              'name': (e['name'] ?? '').toString(),
              'label': (e['label'] ?? '').toString(),
            })
        .toList();
  }

  static Future<void> testVoice(VoiceSettings voice, {String? overrideText}) async {
    await _channel.invokeMethod('testVoice', {
      'text': overrideText ?? voice.successMessage,
      'voiceName': voice.voiceName,
      'volumePercent': voice.volumePercent,
      'restoreVolume': voice.restoreVolume,
      'speechRate': voice.speechRate,
    });
  }

  static Future<FormConfig> parseForm(String url) async {
    final raw = await _channel.invokeMethod<String>('parseForm', {'url': url});
    return FormConfig.fromJson(jsonDecode(raw ?? '{}'));
  }

  static Future<SubmitLog> submitNow(FormConfig config,
      {String label = 'Gửi thủ công', bool announce = true}) async {
    final raw = await _channel.invokeMethod<String>('submitNow', {
      'json': jsonEncode(config.toJson()),
      'label': label,
      'announce': announce,
    });
    final map = jsonDecode(raw ?? '{}') as Map<String, dynamic>;
    map['scheduleLabel'] = label;
    return SubmitLog.fromJson(map);
  }

  static Future<Map<String, dynamic>> checkForm(String url) async {
    final raw = await _channel.invokeMethod<String>('checkForm', {'url': url});
    return Map<String, dynamic>.from(jsonDecode(raw ?? '{}'));
  }

  static Future<List<SubmitLog>> getLogs() async {
    final raw = await _channel.invokeMethod<String>('getLogs');
    return SubmitLog.parseList(raw ?? '[]');
  }

  static Future<void> clearLogs() async {
    await _channel.invokeMethod('clearLogs');
  }

  static Future<void> logSystemEvent({
    required String level,
    required String source,
    required String title,
    String detail = '',
  }) async {
    try {
      await _channel.invokeMethod('logSystemEvent', {
        'level': level,
        'source': source,
        'title': title,
        'detail': detail,
      });
    } catch (_) {}
  }

  static Future<List<SystemEvent>> getSystemEvents() async {
    final raw = await _channel.invokeMethod<String>('getSystemEvents');
    return SystemEvent.parseList(raw ?? '[]');
  }

  static Future<void> clearSystemEvents() async {
    await _channel.invokeMethod('clearSystemEvents');
  }

  static Future<void> openGoogleLogin({String? url}) async {
    await _channel.invokeMethod('openGoogleLogin', {
      if (url != null) 'url': url,
    });
  }

  static Future<void> pickGoogleAccountAndLogin() async {
    await _channel.invokeMethod('pickGoogleAccountAndLogin');
  }

  static Future<Map<String, dynamic>> getDeviceInfo() async {
    final res = await _channel.invokeMethod<Map>('getDeviceInfo');
    return res == null ? {} : Map<String, dynamic>.from(res);
  }

  static Future<bool> getGoogleLoginStatus() async {
    return (await _channel.invokeMethod<bool>('getGoogleLoginStatus')) == true;
  }

  static Future<Map<String, dynamic>> getGoogleAccountInfo() async {
    final res = await _channel.invokeMethod<Map>('getGoogleAccountInfo');
    return {
      'loggedIn': res?['loggedIn'] == true,
      'email': (res?['email'] ?? '').toString(),
    };
  }

  static Future<void> logoutGoogle() async {
    await _channel.invokeMethod('logoutGoogle');
  }

  static Future<Map<String, bool>> getPermissionStatus() async {
    final res = await _channel.invokeMethod<Map>('getPermissionStatus');
    return {
      'exactAlarm': res?['exactAlarm'] == true,
      'ignoreBattery': res?['ignoreBattery'] == true,
      'notifications': res?['notifications'] == true,
    };
  }

  static Future<void> requestNotificationPermission() async {
    await _channel.invokeMethod('requestNotificationPermission');
  }

  static Future<void> openLockScreenNotifSettings() async {
    await _channel.invokeMethod('openLockScreenNotifSettings');
  }

  static Future<void> openExactAlarmSettings() async {
    await _channel.invokeMethod('openExactAlarmSettings');
  }

  static Future<void> requestIgnoreBattery() async {
    await _channel.invokeMethod('requestIgnoreBattery');
  }

  static Future<void> openMiuiBatteryNoRestrict() async {
    await _channel.invokeMethod('openMiuiBatteryNoRestrict');
  }

  static Future<void> openAutoStartSettings() async {
    await _channel.invokeMethod('openAutoStartSettings');
  }

  static Future<Map<String, dynamic>> checkAppUpdate(String currentVersion) async {
    final raw = await _channel.invokeMethod<String>('checkAppUpdate', {
      'currentVersion': currentVersion,
    });
    return Map<String, dynamic>.from(jsonDecode(raw ?? '{}'));
  }

  static void setUpdateProgressHandler(
    void Function(Map<String, dynamic> event)? handler,
  ) {
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'onUpdateProgress' && handler != null) {
        final args = Map<String, dynamic>.from(call.arguments as Map? ?? {});
        handler(args);
      }
    });
  }

  static Future<Map<String, dynamic>> downloadAppUpdate({
    required String downloadUrl,
    required String latestVersion,
    int expectedSize = 0,
    String expectedSha256 = '',
  }) async {
    final raw = await _channel.invokeMethod<String>('downloadAppUpdate', {
      'downloadUrl': downloadUrl,
      'latestVersion': latestVersion,
      'expectedSize': expectedSize,
      'expectedSha256': expectedSha256,
    });
    return Map<String, dynamic>.from(jsonDecode(raw ?? '{}'));
  }

  static Future<Map<String, dynamic>> verifyApkIntegrity({
    required String apkPath,
    int expectedSize = 0,
    String expectedSha256 = '',
  }) async {
    final raw = await _channel.invokeMethod<String>('verifyApkIntegrity', {
      'apkPath': apkPath,
      'expectedSize': expectedSize,
      'expectedSha256': expectedSha256,
    });
    return Map<String, dynamic>.from(jsonDecode(raw ?? '{}'));
  }

  static Future<void> setAutoDownloadUpdate(bool enabled) async {
    await _channel.invokeMethod('setAutoDownloadUpdate', {
      'enabled': enabled,
    });
  }

  static Future<String> installAppUpdate(String apkPath) async {
    return (await _channel.invokeMethod<String>('installAppUpdate', {
          'apkPath': apkPath,
        })) ??
        'ERROR';
  }
}
