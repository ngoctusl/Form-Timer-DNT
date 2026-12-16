import 'package:flutter_test/flutter_test.dart';
import 'package:autoform_dnt/app_version.dart';

void main() {
  test('AppVersion is defined', () {
    expect(AppVersion.version.isNotEmpty, isTrue);
  });
}
