import 'dart:convert';
import 'package:http/http.dart' as http;
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';

/// Offline HTTP client that always serves an empty watch-face catalog payload.
class EmptyFacesHttpClient extends http.BaseClient {
  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    return http.StreamedResponse(
      Stream.value(utf8.encode('{"faces": []}')),
      200,
    );
  }
}

/// Offline [WatchFaceApiService] returning empty local/remote face lists.
class NoNetworkWatchFaceApi extends WatchFaceApiService {
  NoNetworkWatchFaceApi() : super(client: EmptyFacesHttpClient());

  @override
  Future<List<WatchFace>> loadCachedFaces() async => const [];

  @override
  Future<List<WatchFace>> fetchRemoteFaces({
    String endpoint = WatchFaceApiService.defaultGalleryEndpoint,
  }) async => const [];
}
