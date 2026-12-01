import 'package:flutter/cupertino.dart';
import 'ios_colors.dart';

/// Shared surface and chart palette tokens for Health dashboard widgets.
abstract final class HealthColors {
  static const Color metricTileBackground = Color(0xFF1E1E20);
  static const Color segmentedBackground = IosColors.tertiarySystemBackground;
  static const Color segmentedThumb = IosColors.systemGray3;

  // ECG paper & waveform trace
  static const Color ecgPaperBackground = Color(0xFF1A1214);
  static const Color ecgChipInactive = Color(0xFF232326);
  static const Color ecgGridFine = Color(0x18FF453A);
  static const Color ecgGridMajor = Color(0x36FF453A);
  static const Color ecgTraceGlow = Color(0x44FF453A);
  static const Color ecgTrace = IosColors.systemRed;

  // Workout GPS route mini-map
  static const Color routeMapBackground = Color(0xFF131618);
  static const Color routeMapGrid = Color(0x14FFFFFF);
  static const Color routeMarkerStroke = IosColors.label;
}
