import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';

/// Shared confirmation and feedback dialogs for WatchConnectionScreen.
Future<bool?> showOpticalRecognitionDialog(
  BuildContext context, {
  required String advertisedName,
  required bool replaceExistingPair,
}) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.opticalRecognizedTitle),
      content: Text(
        replaceExistingPair
            ? s.opticalReplaceDetail(advertisedName)
            : s.opticalRecognizedDetail(advertisedName),
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          isDefaultAction: true,
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(
            replaceExistingPair ? s.opticalReplacePair : s.opticalStartPairing,
          ),
        ),
      ],
    ),
  );
}

Future<bool?> showConfirmWatchFaceDialog(
  BuildContext context, {
  required bool setupRunning,
}) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.confirmWatchFaceQuestion),
      content: Text(
        setupRunning
            ? s.confirmWatchFaceActiveDetail
            : s.confirmWatchFaceDetail,
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(s.confirmWatchFace),
        ),
      ],
    ),
  );
}

Future<bool?> showResumeWatchSyncDialog(BuildContext context) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.resumeWatchSync),
      content: Text(s.resumeWatchSyncHint),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(s.resumeWatchSync),
        ),
      ],
    ),
  );
}

Future<bool?> showForgetSavedWatchDialog(BuildContext context) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.forgetSavedWatch),
      content: Text(s.forgetSavedWatchDetail),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          isDestructiveAction: true,
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(s.forgetSavedWatchAction),
        ),
      ],
    ),
  );
}

Future<void> showWifiSyncReceiptDialog(
  BuildContext context, {
  required bool queued,
}) {
  final s = Strings.of(context);
  return showCupertinoDialog<void>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.syncCurrentWifi),
      content: Text(queued ? s.wifiReceiptHint : s.connectionRequestRejected),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx),
          child: Text(s.ok),
        ),
      ],
    ),
  );
}
