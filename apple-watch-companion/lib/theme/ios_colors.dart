import 'package:flutter/cupertino.dart';

/// Apple iOS 26.2 & watchOS 26.2 Liquid Glass OLED dark palette tokens.
///
/// Both Apple Watch.app (`com.apple.Bridge`) and Fitness.app lock to OLED Dark
/// appearance (`#000000` canvas, `#1C1C1E` inset cards) while Health.app adds
/// semantic category ambient top-glows and tinted Liquid Glass surfaces.
class IosColors {
  IosColors._();

  // Backgrounds & Surfaces
  static const Color systemBackground = Color(0xFF000000);
  static const Color secondarySystemBackground = Color(0xFF1C1C1E);
  static const Color tertiarySystemBackground = Color(0xFF2C2C2E);
  static const Color elevatedBackground = Color(0xFF242426);
  static const Color groupedBackground = Color(0xFF000000);
  static const Color secondaryGroupedBackground = Color(0xFF1C1C1E);
  static const Color modalSheetBackground = Color(0xFF1C1C1E);
  static const Color searchFieldBackground = Color(0xFF1E1E21);
  static const Color cellHighlight = Color(0xFF2C2C2E);
  static const Color barBackground = Color(0xD90A0A0C);
  static const Color tabBarBackground = Color(0xCC1C1C20);
  static const Color systemNavBarBackground = Color(0x00000000);

  // iOS 26.2 Liquid Glass Surfaces
  static const Color glassFill = Color(0xC2222226);
  static const Color glassFillStrong = Color(0xD628282D);
  static const Color glassActivePill = Color(0x26FFFFFF);
  static const Color glassSpecularBorder = Color(0x2EFFFFFF);
  static const Color glassSpecularBorderSoft = Color(0x17FFFFFF);
  static const Color glassInnerHighlight = Color(0x14FFFFFF);
  static const Color cardSpecularBorder = Color(0x12FFFFFF);
  static const Color bottomScrimDark = Color(0xE8000000);

  // Separators & Borders
  static const Color separator = Color(0xFF333336);
  static const Color opaqueSeparator = Color(0xFF545458);
  static const Color hairlineBorder = Color(0x52545458);

  // Text Colors
  static const Color label = Color(0xFFFFFFFF);
  static const Color secondaryLabel = Color(0xFF8E8E93);
  static const Color tertiaryLabel = Color(0xFF48484A);
  static const Color quaternaryLabel = Color(0xFF3A3A3C);

  // System Accents
  static const Color systemBlue = Color(0xFF0A84FF);
  static const Color systemGreen = Color(0xFF30D158);
  static const Color systemIndigo = Color(0xFF5E5CE6);
  static const Color systemOrange = Color(0xFFFF9F0A);
  static const Color systemPink = Color(0xFFFF375F);
  static const Color systemPurple = Color(0xFFBF5AF2);
  static const Color systemRed = Color(0xFFFF453A);
  static const Color systemTeal = Color(0xFF64D2FF);
  static const Color systemYellow = Color(0xFFFFD60A);
  static const Color systemGray = Color(0xFF8E8E93);
  static const Color systemGray2 = Color(0xFF636366);
  static const Color systemGray3 = Color(0xFF48484A);
  static const Color systemGray4 = Color(0xFF3A3A3C);
  static const Color systemGray5 = Color(0xFF2C2C2E);
  static const Color systemGray6 = Color(0xFF1C1C1E);

  // Watch Ultra, Face Editor & Gallery Accents
  static const Color ultraOrange = Color(0xFFFF5E00);
  static const Color titaniumCase = Color(0xFF8C8A85);
  static const Color actionButtonOrange = Color(0xFFFF6B00);
  static const Color editorSelectionGreen = Color(0xFF00E575);
  static const Color watchActiveGreen = Color(0xFF00E575);
  static const Color galleryHeroTop = Color(0xFF5874F0);
  static const Color galleryHeroMid = Color(0xFF2B345F);
  static const Color galleryHeroBottom = Color(0xFF16171C);

  // Fitness.app & Activity Rings Accents
  static const Color activityRed = Color(0xFFFA114F);
  static const Color activityGreen = Color(0xFFA6FF00);
  static const Color fitnessLime = Color(0xFFA6FF00);
  static const Color activityBlue = Color(0xFF00D1FF);
  static const Color fitnessStepsPurple = Color(0xFFAF8CFF);
  static const Color fitnessDistanceCyan = Color(0xFF00C7FE);

  // Health.app Category Ambient Top-Glow Tints (iOS 26.2)
  static const Color healthActivityGlow = Color(0xFF7A2D0C);
  static const Color healthHeartGlow = Color(0xFF6A1026);
  static const Color healthSleepGlow = Color(0xFF222A6B);
  static const Color healthVitalsGlow = Color(0xFF621127);
  static const Color healthHearingGlow = Color(0xFF0C3D75);
  static const Color healthWorkoutsGlow = Color(0xFF224B12);
  static const Color healthActivityAccent = Color(0xFFFF5E1A);

  // Watch Hardware Frame Palette
  static const Color nightModeRed = Color(0xFFFF2D55);
  static const Color watchCaseBorder = Color(0xFF1E1E22);
  static const Color watchCaseTitaniumLight = Color(0xFFC4C1BA);
  static const Color watchCaseTitaniumMid = Color(0xFF8C8A84);
  static const Color watchCaseTitaniumDark = Color(0xFF4D4B47);
  static const Color watchCaseDarkLight = Color(0xFF45454A);
  static const Color watchCaseDarkMid = Color(0xFF26262A);
  static const Color watchCaseDarkShadow = Color(0xFF121215);
  static const Color watchBandDark = Color(0xFF222226);

  // iOS 26.2 NanoFaceGallery.framework/Assets.car FaceBorder tokens
  static const Color faceBorderBackground = Color(0xFF000000);
  static const Color faceBorderOverlay = Color(0xFF434345);
  static const Color faceBorderOverlayDimmed = Color(0xFF363638);
}
