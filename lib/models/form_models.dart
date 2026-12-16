import 'dart:convert';

class FormFieldConfig {
  final String entryId;
  final String title;
  final int type;
  final bool requiredField;
  final List<String> options;
  String value;
  final int pageIndex;
  final Map<String, String> optionRoutes;

  FormFieldConfig({
    required this.entryId,
    required this.title,
    required this.type,
    required this.requiredField,
    required this.options,
    required this.value,
    this.pageIndex = 0,
    this.optionRoutes = const {},
  });

  Map<String, dynamic> toJson() => {
        'entryId': entryId,
        'title': title,
        'type': type,
        'requiredField': requiredField,
        'options': options,
        'value': value,
        'pageIndex': pageIndex,
        if (optionRoutes.isNotEmpty) 'optionRoutes': optionRoutes,
      };

  factory FormFieldConfig.fromJson(Map<String, dynamic> j) => FormFieldConfig(
        entryId: j['entryId']?.toString() ?? '',
        title: j['title']?.toString() ?? '',
        type: (j['type'] as num?)?.toInt() ?? 0,
        requiredField: j['requiredField'] == true,
        options: (j['options'] as List?)?.map((e) => e.toString()).toList() ?? [],
        value: j['value']?.toString() ?? '',
        pageIndex: (j['pageIndex'] as num?)?.toInt() ?? 0,
        optionRoutes: (j['optionRoutes'] is Map)
            ? Map<String, String>.from((j['optionRoutes'] as Map).map((k, v) => MapEntry(k.toString(), v.toString())))
            : const {},
      );
}

class FormConfig {
  String formUrl;
  String title;
  String expectedConfirmation;
  bool requiresGoogleLogin;
  bool anonymousSubmit;
  int totalPages;
  Map<String, int> sectionPages;
  List<FormFieldConfig> fields;

  FormConfig({
    required this.formUrl,
    required this.title,
    required this.expectedConfirmation,
    this.requiresGoogleLogin = false,
    this.anonymousSubmit = false,
    this.totalPages = 1,
    this.sectionPages = const {},
    required this.fields,
  });

  int get requiredCount => fields.where((f) => f.requiredField).length;
  int get filledRequiredCount =>
      fields.where((f) => f.requiredField && f.value.trim().isNotEmpty).length;
  bool get isReadyToSubmit => filledRequiredCount == requiredCount;

  Map<String, dynamic> toJson() => {
        'formUrl': formUrl,
        'title': title,
        'expectedConfirmation': expectedConfirmation,
        'requiresGoogleLogin': requiresGoogleLogin,
        'anonymousSubmit': requiresGoogleLogin ? false : anonymousSubmit,
        'totalPages': totalPages,
        if (sectionPages.isNotEmpty) 'sectionPages': sectionPages,
        'fields': fields.map((f) => f.toJson()).toList(),
      };

  factory FormConfig.fromJson(Map<String, dynamic> j) => FormConfig(
        formUrl: j['formUrl']?.toString() ?? '',
        title: j['title']?.toString() ?? 'Google Form',
        expectedConfirmation: j['expectedConfirmation']?.toString() ?? '',
        requiresGoogleLogin: j['requiresGoogleLogin'] == true,
        anonymousSubmit: j['requiresGoogleLogin'] == true
            ? false
            : (j['anonymousSubmit'] ?? false) == true,
        totalPages: (j['totalPages'] as num?)?.toInt() ?? 1,
        sectionPages: (j['sectionPages'] is Map)
            ? Map<String, int>.from((j['sectionPages'] as Map).map((k, v) => MapEntry(k.toString(), (v as num).toInt())))
            : const {},
        fields: (j['fields'] as List?)
                ?.map((e) => FormFieldConfig.fromJson(Map<String, dynamic>.from(e)))
                .toList() ??
            [],
      );

  static FormConfig defaultMuongBamForm() => FormConfig(
        formUrl:
            'https://docs.google.com/forms/d/e/1FAIpQLSfwIIm4FsXVN4phuCnMszlMbS0pZnXKaUZXaLwKlXuH4RKl2g/viewform?usp=header',
        title:
            'Việc chấp hành thời gian bắt đầu buổi làm việc buổi chiều vào lúc 13 giờ 30 phút ngày 16/12/2026',
        expectedConfirmation: 'Chúc đồng chí có ngày làm việc hiệu quả.',
        fields: [
          FormFieldConfig(
            entryId: '2008981106',
            title: 'Họ và tên',
            type: 0,
            requiredField: true,
            options: [],
            value: 'Dương Ngọc Tú',
          ),
          FormFieldConfig(
            entryId: '543511277',
            title: 'Chức vụ',
            type: 3,
            requiredField: true,
            options: [
              'Bí thư Đảng ủy xã',
              'Phó Bí thư thường trực Đảng ủy xã',
              'Chủ tịch UBND xã',
              'Phó Chủ tịch HĐND xã',
              'Phó Chủ tịch UBND xã',
              'Chủ nhiệm UBKT',
              'Trưởng ban xây dựng Đảng',
              'Chủ tịch Ủy ban Mặt trận Tổ quốc Việt Nam xã',
              'Trưởng phòng',
              'Giám đốc',
              'Hiệu trưởng',
              'Phó Chánh Văn phòng',
              'Phó Chủ nhiệm UBKT',
              'Phó Ban xây dựng Đảng',
              'Phó Chủ tịch Ủy ban Mặt trận Tổ quốc Việt Nam xã',
              'Phó Trưởng phòng',
              'Phó Giám đốc',
              'Phó Hiệu trưởng',
              'Chuyên viên',
              'Nhân viên - đối với viên chức',
              'Nhân viên Hợp đồng',
              'Chức vụ khác',
            ],
            value: 'Nhân viên - đối với viên chức',
          ),
          FormFieldConfig(
            entryId: '442216831',
            title: 'Đơn vị công tác',
            type: 3,
            requiredField: true,
            options: [
              'Đảng ủy xã',
              'Hội đồng nhân dân xã',
              'Ủy ban nhân dân xã',
              'Ủy ban Mặt trận Tổ quốc Việt Nam xã',
              'Văn phòng Đảng ủy xã',
              'Ủy ban kiểm tra',
              'Ban xây dựng Đảng',
              'Văn phòng HĐND, UBND xã',
              'Phòng Kinh tế',
              'Phòng Văn hóa, Xã hội',
              'Trung tâm Dịch vụ tổng hợp',
              'Trung tâm Phục vụ hành chính công',
              'Trạm Y tế',
              'Trường Mầm non Tuổi thơ Mường Bám',
              'Trường Tiểu học Mường Bám',
              'Trường Trung học cơ sở Mường Bám',
            ],
            value: 'Trường Trung học cơ sở Mường Bám',
          ),
          FormFieldConfig(
            entryId: '147065950',
            title:
                'Việc chấp hành thời gian bắt đầu làm việc phải có mặt phòng làm việc cơ quan tại thời điểm 13 giờ 30 phút',
            type: 2,
            requiredField: true,
            options: [
              'Có mặt',
              'Vắng mặt có lý do',
              'Vắng mặt không có lý do',
            ],
            value: 'Có mặt',
          ),
          FormFieldConfig(
            entryId: '602301944',
            title: 'Lý do vắng mặt',
            type: 0,
            requiredField: false,
            options: [],
            value: '',
          ),
        ],
      );
}

class VoiceSettings {
  bool enabled;
  String voiceName;
  int volumePercent;
  bool restoreVolume;
  double speechRate;
  String successMessage;
  String failureMessage;

  VoiceSettings({
    this.enabled = true,
    this.voiceName = '',
    this.volumePercent = 85,
    this.restoreVolume = true,
    this.speechRate = 1.0,
    this.successMessage = 'Đã điểm danh thành công',
    this.failureMessage = 'Cảnh báo, gửi biểu mẫu thất bại, vui lòng kiểm tra lại',
  });

  Map<String, dynamic> toJson() => {
        'enabled': enabled,
        'voiceName': voiceName,
        'volumePercent': volumePercent,
        'restoreVolume': restoreVolume,
        'speechRate': speechRate,
        'successMessage': successMessage,
        'failureMessage': failureMessage,
      };

  factory VoiceSettings.fromJson(Map<String, dynamic> j) => VoiceSettings(
        enabled: j['enabled'] != false,
        voiceName: j['voiceName']?.toString() ?? '',
        volumePercent: (j['volumePercent'] as num?)?.toInt() ?? 85,
        restoreVolume: j['restoreVolume'] != false,
        speechRate: (j['speechRate'] as num?)?.toDouble() ?? 1.0,
        successMessage: j['successMessage']?.toString() ?? 'Đã điểm danh thành công',
        failureMessage: j['failureMessage']?.toString() ??
            'Cảnh báo, gửi biểu mẫu thất bại, vui lòng kiểm tra lại',
      );
}

class ScheduleItem {
  int id;
  String label;
  int hour;
  int minute;
  int endHour;
  int endMinute;
  int jitterMinutes;
  List<int> daysOfWeek;
  bool enabled;

  ScheduleItem({
    required this.id,
    required this.label,
    required this.hour,
    required this.minute,
    int? endHour,
    int? endMinute,
    this.jitterMinutes = 2,
    required this.daysOfWeek,
    this.enabled = true,
  })  : endHour = endHour ?? (((hour * 60 + minute + jitterMinutes) ~/ 60) % 24),
        endMinute = endMinute ?? ((hour * 60 + minute + jitterMinutes) % 60);

  int get windowMinutes {
    final diff = (endHour * 60 + endMinute) - (hour * 60 + minute);
    return diff > 0 ? diff : 0;
  }

  String get windowLabel {
    final mins = windowMinutes;
    if (mins <= 0) return 'Gửi đúng giờ cố định';
    if (mins < 60) return 'Ngẫu nhiên trong $mins phút';
    final h = mins ~/ 60;
    final m = mins % 60;
    return m == 0
        ? 'Ngẫu nhiên trong $h giờ'
        : 'Ngẫu nhiên trong $h giờ $m phút';
  }

  Map<String, dynamic> toJson() => {
        'id': id,
        'label': label,
        'hour': hour,
        'minute': minute,
        'endHour': endHour,
        'endMinute': endMinute,
        'jitterMinutes': windowMinutes,
        'daysOfWeek': daysOfWeek,
        'enabled': enabled,
      };

  factory ScheduleItem.fromJson(Map<String, dynamic> j) {
    final h = (j['hour'] as num?)?.toInt() ?? 13;
    final m = (j['minute'] as num?)?.toInt() ?? 25;
    final jit = (j['jitterMinutes'] as num?)?.toInt() ?? 4;
    final eh = j.containsKey('endHour')
        ? (j['endHour'] as num?)?.toInt() ?? h
        : (((h * 60 + m + jit) ~/ 60) % 24);
    final em = j.containsKey('endMinute')
        ? (j['endMinute'] as num?)?.toInt() ?? m
        : ((h * 60 + m + jit) % 60);
    return ScheduleItem(
      id: (j['id'] as num?)?.toInt() ?? 100,
      label: j['label']?.toString() ?? 'Lịch tự động',
      hour: h,
      minute: m,
      endHour: eh,
      endMinute: em,
      jitterMinutes: jit,
      daysOfWeek: (j['daysOfWeek'] as List?)
              ?.map((e) => (e as num).toInt())
              .toList() ??
          [1, 2, 3, 4, 5],
      enabled: j['enabled'] == true,
    );
  }

  static List<ScheduleItem> defaultSchedules() => [
        ScheduleItem(
          id: 101,
          label: 'Điểm danh đầu giờ chiều',
          hour: 13,
          minute: 25,
          endHour: 13,
          endMinute: 29,
          jitterMinutes: 4,
          daysOfWeek: [1, 2, 3, 4, 5],
          enabled: false,
        ),
      ];
}

class SubmitLog {
  final String status;
  final int httpCode;
  final String serverMessage;
  final String formTitle;
  final String htmlSnippet;
  final String timestamp;
  final String scheduleLabel;

  SubmitLog({
    required this.status,
    required this.httpCode,
    required this.serverMessage,
    required this.formTitle,
    required this.htmlSnippet,
    required this.timestamp,
    required this.scheduleLabel,
  });

  factory SubmitLog.fromJson(Map<String, dynamic> j) => SubmitLog(
        status: j['status']?.toString() ?? 'UNKNOWN',
        httpCode: (j['httpCode'] as num?)?.toInt() ?? 0,
        serverMessage: j['serverMessage']?.toString() ?? '',
        formTitle: j['formTitle']?.toString() ?? '',
        htmlSnippet: j['htmlSnippet']?.toString() ?? '',
        timestamp: j['timestamp']?.toString() ?? '',
        scheduleLabel: j['scheduleLabel']?.toString() ?? '',
      );

  static List<SubmitLog> parseList(String rawJson) {
    try {
      final list = jsonDecode(rawJson) as List;
      return list
          .map((e) => SubmitLog.fromJson(Map<String, dynamic>.from(e)))
          .toList();
    } catch (_) {
      return [];
    }
  }
}

class SystemEvent {
  final String level;
  final String source;
  final String title;
  final String detail;
  final String timestamp;

  SystemEvent({
    required this.level,
    required this.source,
    required this.title,
    required this.detail,
    required this.timestamp,
  });

  factory SystemEvent.fromJson(Map<String, dynamic> j) => SystemEvent(
        level: j['level']?.toString() ?? 'INFO',
        source: j['source']?.toString() ?? 'App',
        title: j['title']?.toString() ?? '',
        detail: j['detail']?.toString() ?? '',
        timestamp: j['timestamp']?.toString() ?? '',
      );

  static List<SystemEvent> parseList(String rawJson) {
    try {
      final list = jsonDecode(rawJson) as List;
      return list
          .map((e) => SystemEvent.fromJson(Map<String, dynamic>.from(e)))
          .toList();
    } catch (_) {
      return [];
    }
  }
}
