package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;

public final class NsurlSessionArchiveCodecTest {

    // Real macOS Foundation/CFNetwork NSKeyedArchiver outputs (requiringSecureCoding: true)
    private static final String APPLE_REQUEST_GET_HEADERS = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGvEBgLDHh5f4CGh4hGTF6KbouMmJmam5ydnqJVJG51bGzfEDgNDg8QERITFBUWFxgZGhscHR4fICEiIyQlJicoKSor
            LC0uLzAxMjM0NTY3ODk6Ozw9Pj9AQUJDREVGR0VGRUZKS0xNTk5OTUtTTlVWRlhGRkdGRl5fTmFORUZkRkZnTk5FR15GbE5uRkZG
            ckZOdUZOXxAYcmVxdWlyZXNETlNTRUNWYWxpZGF0aW9uXxASaXNXZWJTZWFyY2hDb250ZW50XxAfX19uc3VybHJlcXVlc3RfcHJv
            dG9fcHJvcF9vYmpfOV8QFGFsbG93ZWRQcm90b2NvbFR5cGVzXWJsb2NrVHJhY2tlcnNfEB5hbGxvd3NDb25zdHJhaW5lZE5ldHdv
            cmtBY2Nlc3NfEBNhc3N1bWVzSFRUUDNDYXBhYmxlXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTBfECBfX25zdXJs
            cmVxdWVzdF9wcm90b19wcm9wX29ial8xMVthdHRyaWJ1dGlvbl8QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzEyXxAg
            X19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMjBfEBpfX25zdXJscmVxdWVzdF9wcm90b19wcm9wc18QIF9fbnN1cmxyZXF1
            ZXN0X3Byb3RvX3Byb3Bfb2JqXzIxXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTNfECBfX25zdXJscmVxdWVzdF9w
            cm90b19wcm9wX29ial8xNF8QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzE1XxAgX19uc3VybHJlcXVlc3RfcHJvdG9f
            cHJvcF9vYmpfMTZfECBfX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8xN18QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bf
            b2JqXzE4XxAWdXNlRW5oYW5jZWRQcml2YWN5TW9kZV8QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzE5XxAlYWxsb3dQ
            cml2YXRlQWNjZXNzVG9rZW5zRm9yVGhpcmRQYXJ0eV8QE2FsbG93c1BlcnNpc3RlbnRETlNfEB9fX25zdXJscmVxdWVzdF9wcm90
            b19wcm9wX29ial8wXxAecmVxdWlyZXNTaG9ydENvbm5lY3Rpb25UaW1lb3V0XxAWcHJpdmFjeVByb3h5RmFpbENsb3NlZF8QGnBh
            eWxvYWRUcmFuc21pc3Npb25UaW1lb3V0XxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMV8QJ2NvbnRlbnREaXNwb3Np
            dGlvbkVuY29kaW5nRmFsbGJhY2tBcnJheV8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzJedHJhY2tlckNvbnRleHRZ
            YWxsb3dzVUNBXxAUcHJvaGliaXRQcml2YWN5UHJveHlfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8zXxAwcHJpdmFj
            eVByb3h5RmFpbENsb3NlZEZvclVucmVhY2hhYmxlTm9uTWFpbkhvc3RzXxApcHJpdmFjeVByb3h5RmFpbENsb3NlZEZvclVucmVh
            Y2hhYmxlSG9zdHNWJGNsYXNzXxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfNF8QGGJvdW5kSW50ZXJmYWNlSWRlbnRp
            Zmllcl8QHGFsbG93c0V4cGVuc2l2ZU5ldHdvcmtBY2Nlc3NfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial81XxAQc3Rh
            cnRUaW1lb3V0VGltZV8QEnByZXZlbnRIU1RTU3RvcmFnZV8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzZfEBljb29r
            aWVQYXJ0aXRpb25JZGVudGlmaWVyUiQwXxAiZmFpbEluc2VjdXJlTG9hZFdpdGhIVFRQU0ROU1JlY29yZFxrbm93blRyYWNrZXJa
            aWdub3JlSFNUU1IkMV8QG2FsbG93T25seVBhcnRpdGlvbmVkQ29va2llc18QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2Jq
            XzdSJDJfECFzY2hlbWVXYXNVcGdyYWRlZER1ZVRvRHluYW1pY0hTVFNfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial84
            EAAIgAIICIAJgAoQAIALgACAAIAAgAuACoAMgACADYAOCIAPCAiAAggIIwAAAAAAAAAAgAOAAIAGgAAIgAcICIAXgACAAIACCIAI
            gAAQAggICBAJCIAAEBYIgAAJ03oye059fldOUy5iYXNlW05TLnJlbGF0aXZlgACABYAEXxBxaHR0cHM6Ly9tZXN1LmFwcGxlLmNv
            bS9hc3NldHMvd2F0Y2gvY29tX2FwcGxlX01vYmlsZUFzc2V0X1NvZnR3YXJlVXBkYXRlL2NvbV9hcHBsZV9Nb2JpbGVBc3NldF9T
            b2Z0d2FyZVVwZGF0ZS54bWzSgYKDhFokY2xhc3NuYW1lWCRjbGFzc2VzVU5TVVJMooOFWE5TT2JqZWN0I0BOAAAAAAAAEAERAYQI
            E///////////U0dFVNONjjKPk5dXTlMua2V5c1pOUy5vYmplY3Rzo5CRkoAQgBGAEqOUlZaAE4AUgBWAFlpVc2VyLUFnZW50XxAP
            QWNjZXB0LUVuY29kaW5nWF9faGhhYV9fXxAPTW9iaWxlQXNzZXQvMS4wVGd6aXBfEJQNCg0KWW5Cc2FYTjBNRERTQVFJREJWcFZj
            MlZ5TFVGblpXNTBYeEFQUVdOalpYQjBMVVZ1WTI5a2FXNW5vUVJmRUE5TmIySnBiR1ZCYzNObGRDOHhMakNoQmxSbmVtbHdDQTBZ
            S2l3K1FBQUFBQUFBQUFFQkFBQUFBQUFBQUFjQUFBQUFBQUFBQUFBQUFBQUFBQUJG0oGCn6BfEBNOU011dGFibGVEaWN0aW9uYXJ5
            o5+hhVxOU0RpY3Rpb25hcnnSgYKjpF8QE05TTXV0YWJsZVVSTFJlcXVlc3SjpaaFXxATTlNNdXRhYmxlVVJMUmVxdWVzdFxOU1VS
            TFJlcXVlc3QACAARABoAJAApADIANwBJAEwAUQBTAG4AdADnAQIBFwE5AVABXgF/AZUBuAHbAecCCgItAkoCbQKQArMC1gL5AxwD
            PwNYA3sDowO5A9sD/AQVBDIEVAR+BKAErwS5BNAE8gUlBVEFWAV6BZUFtAXWBekF/gYgBjwGPwZkBnEGfAZ/Bp0GvwbCBuYHCAcK
            BwsHDQcOBw8HEQcTBxUHFwcZBxsHHQcfByEHIwclBycHKQcqBywHLQcuBzAHMQcyBzsHPQc/B0EHQwdEB0YHRwdIB0oHTAdOB1AH
            UQdTB1UHVwdYB1kHWgdcB10HXwdhB2IHZAdlB2wHdAeAB4IHhAeGB/oH/wgKCBMIGQgcCCUILggwCDMINAg9CEEISAhQCFsIXwhh
            CGMIZQhpCGsIbQhvCHEIfAiOCJcIqQiuCUUJSglgCWQJcQl2CYwJkAmmAAAAAAAAAgEAAAAAAAAApwAAAAAAAAAAAAAAAAAACbM=
            """;

    private static final String APPLE_REQUEST_GET_PLAIN = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGsCww/bXN0ekJ7Tnx9VSRudWxs3xAyDQ4PEBESExQVFhcYGRobHB0eHyAhIiMkJSYnKCkqKywtLi8wMTIzNDU2Nzg5
            Ojs8PT4/P0FCP0FFRkE/QUpBQUFGTkZFP0Y/Pz8/P0ZWV04/WVo/P11eQV1FP2M/Y2ZFP2lXP18QImZhaWxJbnNlY3VyZUxvYWRX
            aXRoSFRUUFNETlNSZWNvcmRfECVhbGxvd1ByaXZhdGVBY2Nlc3NUb2tlbnNGb3JUaGlyZFBhcnR5XxAfX19uc3VybHJlcXVlc3Rf
            cHJvdG9fcHJvcF9vYmpfNFthdHRyaWJ1dGlvbl8QMHByaXZhY3lQcm94eUZhaWxDbG9zZWRGb3JVbnJlYWNoYWJsZU5vbk1haW5I
            b3N0c18QGGJvdW5kSW50ZXJmYWNlSWRlbnRpZmllcl8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzZfEB5hbGxvd3ND
            b25zdHJhaW5lZE5ldHdvcmtBY2Nlc3NedHJhY2tlckNvbnRleHRfEBZwcml2YWN5UHJveHlGYWlsQ2xvc2VkXxAnY29udGVudERp
            c3Bvc2l0aW9uRW5jb2RpbmdGYWxsYmFja0FycmF5XxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMV8QH19fbnN1cmxy
            ZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzhfEBljb29raWVQYXJ0aXRpb25JZGVudGlmaWVyXxAaX19uc3VybHJlcXVlc3RfcHJvdG9f
            cHJvcHNfEBRhbGxvd2VkUHJvdG9jb2xUeXBlc18QGnBheWxvYWRUcmFuc21pc3Npb25UaW1lb3V0WWFsbG93c1VDQV8QH19fbnN1
            cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzNfEClwcml2YWN5UHJveHlGYWlsQ2xvc2VkRm9yVW5yZWFjaGFibGVIb3N0c18QGHJl
            cXVpcmVzRE5TU0VDVmFsaWRhdGlvbl8QE2FsbG93c1BlcnNpc3RlbnRETlNfEBRwcm9oaWJpdFByaXZhY3lQcm94eV8QFnVzZUVu
            aGFuY2VkUHJpdmFjeU1vZGVdYmxvY2tUcmFja2Vyc18QHnJlcXVpcmVzU2hvcnRDb25uZWN0aW9uVGltZW91dF8QHGFsbG93c0V4
            cGVuc2l2ZU5ldHdvcmtBY2Nlc3NSJDBfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial81XxAQc3RhcnRUaW1lb3V0VGlt
            ZVxrbm93blRyYWNrZXJWJGNsYXNzUiQxXxAhc2NoZW1lV2FzVXBncmFkZWREdWVUb0R5bmFtaWNIU1RTXxATYXNzdW1lc0hUVFAz
            Q2FwYWJsZV8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzBSJDJfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29i
            al83XxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTBfECBfX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8xMVpp
            Z25vcmVIU1RTXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTJfEBJwcmV2ZW50SFNUU1N0b3JhZ2VfECBfX25zdXJs
            cmVxdWVzdF9wcm90b19wcm9wX29ial8xM18QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzJfECBfX25zdXJscmVxdWVz
            dF9wcm90b19wcm9wX29ial8xNF8QG2FsbG93T25seVBhcnRpdGlvbmVkQ29va2llc18QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3By
            b3Bfb2JqXzE1XxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfOV8QEmlzV2ViU2VhcmNoQ29udGVudAgIgAAQAAiAAIAH
            EACAAAiAAIADgACAAIAAIwAAAAAAAAAAgAcICAgICAgQAoAICIALEAkICIACEBCAAIACgAcIgAkIgAmABoAHCIAKgAgICNNuLG9B
            cXJXTlMuYmFzZVtOUy5yZWxhdGl2ZYAAgAWABF8QI2h0dHBzOi8vZXhhbXBsZS5pbnZhbGlkL2NhdGFsb2cueG1s0nV2d3haJGNs
            YXNzbmFtZVgkY2xhc3Nlc1VOU1VSTKJ3eVhOU09iamVjdCNATgAAAAAAAAkT///////////SdXZ+f1xOU1VSTFJlcXVlc3SigHlc
            TlNVUkxSZXF1ZXN0AAgAEQAaACQAKQAyADcASQBMAFEAUwBgAGYAzQDyARoBPAFIAXsBlgG4AdkB6AIBAisCTQJvAosCqAK/AtwC
            5gMIAzQDTwNlA3wDlQOjA8QD4wPmBAgEGwQoBC8EMgRWBGwEjgSRBLME1gT5BQQFJwU8BV8FgQWkBcIF5QYHBhwGHQYeBiAGIgYj
            BiUGJwYpBisGLAYuBjAGMgY0BjYGPwZBBkIGQwZEBkUGRgZHBkkGSwZMBk4GUAZRBlIGVAZWBlgGWgZcBl0GXwZgBmIGZAZmBmcG
            aQZrBmwGbQZ0BnwGiAaKBowGjga0BrkGxAbNBtMG1gbfBugG6QbyBvcHBAcHAAAAAAAAAgEAAAAAAAAAgQAAAAAAAAAAAAAAAAAA
            BxQ=
            """;

    private static final String APPLE_REQUEST_POST_BODY = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGvEBgLDHh5f4CGTIdGXoluiouXmJmam5ydoaJVJG51bGzfEDgNDg8QERITFBUWFxgZGhscHR4fICEiIyQlJicoKSor
            LC0uLzAxMjM0NTY3ODk6Ozw9Pj9AQUJDREVGR0VGRUZKS0xNTk9PTUtTT1VWRlhGRkdGRl5fT2FPRUZLRkZnT09FR15GbE9uRkZG
            ckZPdUZPXxAYcmVxdWlyZXNETlNTRUNWYWxpZGF0aW9uXxASaXNXZWJTZWFyY2hDb250ZW50XxAfX19uc3VybHJlcXVlc3RfcHJv
            dG9fcHJvcF9vYmpfOV8QFGFsbG93ZWRQcm90b2NvbFR5cGVzXWJsb2NrVHJhY2tlcnNfEB5hbGxvd3NDb25zdHJhaW5lZE5ldHdv
            cmtBY2Nlc3NfEBNhc3N1bWVzSFRUUDNDYXBhYmxlXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTBfECBfX25zdXJs
            cmVxdWVzdF9wcm90b19wcm9wX29ial8xMVthdHRyaWJ1dGlvbl8QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzEyXxAg
            X19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMjBfEBpfX25zdXJscmVxdWVzdF9wcm90b19wcm9wc18QIF9fbnN1cmxyZXF1
            ZXN0X3Byb3RvX3Byb3Bfb2JqXzIxXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTNfECBfX25zdXJscmVxdWVzdF9w
            cm90b19wcm9wX29ial8xNF8QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzE1XxAgX19uc3VybHJlcXVlc3RfcHJvdG9f
            cHJvcF9vYmpfMTZfECBfX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8xN18QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bf
            b2JqXzE4XxAWdXNlRW5oYW5jZWRQcml2YWN5TW9kZV8QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzE5XxAlYWxsb3dQ
            cml2YXRlQWNjZXNzVG9rZW5zRm9yVGhpcmRQYXJ0eV8QE2FsbG93c1BlcnNpc3RlbnRETlNfEB9fX25zdXJscmVxdWVzdF9wcm90
            b19wcm9wX29ial8wXxAecmVxdWlyZXNTaG9ydENvbm5lY3Rpb25UaW1lb3V0XxAWcHJpdmFjeVByb3h5RmFpbENsb3NlZF8QGnBh
            eWxvYWRUcmFuc21pc3Npb25UaW1lb3V0XxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMV8QJ2NvbnRlbnREaXNwb3Np
            dGlvbkVuY29kaW5nRmFsbGJhY2tBcnJheV8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzJedHJhY2tlckNvbnRleHRZ
            YWxsb3dzVUNBXxAUcHJvaGliaXRQcml2YWN5UHJveHlfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8zXxAwcHJpdmFj
            eVByb3h5RmFpbENsb3NlZEZvclVucmVhY2hhYmxlTm9uTWFpbkhvc3RzXxApcHJpdmFjeVByb3h5RmFpbENsb3NlZEZvclVucmVh
            Y2hhYmxlSG9zdHNWJGNsYXNzXxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfNF8QGGJvdW5kSW50ZXJmYWNlSWRlbnRp
            Zmllcl8QHGFsbG93c0V4cGVuc2l2ZU5ldHdvcmtBY2Nlc3NfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial81XxAQc3Rh
            cnRUaW1lb3V0VGltZV8QEnByZXZlbnRIU1RTU3RvcmFnZV8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzZfEBljb29r
            aWVQYXJ0aXRpb25JZGVudGlmaWVyUiQwXxAiZmFpbEluc2VjdXJlTG9hZFdpdGhIVFRQU0ROU1JlY29yZFxrbm93blRyYWNrZXJa
            aWdub3JlSFNUU1IkMV8QG2FsbG93T25seVBhcnRpdGlvbmVkQ29va2llc18QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2Jq
            XzdSJDJfECFzY2hlbWVXYXNVcGdyYWRlZER1ZVRvRHluYW1pY0hTVFNfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial84
            EAAIgAIICIAJgAcQAIAKgBaAAIAAgAqAB4ALgACADIANCIAOCAiAAggIIwAAAAAAAAAAgAOAAIAGgAAIgAcICIAXgACAAIACCIAI
            gAAQAggICBAJCIAAEBYIgAAJ03oye099fldOUy5iYXNlW05TLnJlbGF0aXZlgACABYAEXxAlaHR0cHM6Ly9leGFtcGxlLmludmFs
            aWQvYXBpL3YxL3N1Ym1pdNKBgoOEWiRjbGFzc25hbWVYJGNsYXNzZXNVTlNVUkyig4VYTlNPYmplY3QjQD4AAAAAAAARAYQIE///
            ////////VFBPU1TTjI0yjpKWV05TLmtleXNaTlMub2JqZWN0c6OPkJGAD4AQgBGjk5SVgBKAE4AUgBVYX19oaGFhX19cQ29udGVu
            dC1UeXBlXkNvbnRlbnQtTGVuZ3RoXxCcDQoNClluQnNhWE4wTUREU0FRSURCVnhEYjI1MFpXNTBMVlI1Y0dWZVEyOXVkR1Z1ZEMx
            TVpXNW5kR2loQkY4UUdHRndjR3hwWTJGMGFXOXVMMjlqZEdWMExYTjBjbVZoYmFFR1VUUUlEUm9wSzBaSUFBQUFBQUFBQVFFQUFB
            QUFBQUFBQndBQUFBQUFBQUFBQUFBQUFBQUFBRW89XxAYYXBwbGljYXRpb24vb2N0ZXQtc3RyZWFtUTTSgYKen18QE05TTXV0YWJs
            ZURpY3Rpb25hcnmjnqCFXE5TRGljdGlvbmFyeUTerb7v0oGCo6RfEBNOU011dGFibGVVUkxSZXF1ZXN0o6WmhV8QE05TTXV0YWJs
            ZVVSTFJlcXVlc3RcTlNVUkxSZXF1ZXN0AAgAEQAaACQAKQAyADcASQBMAFEAUwBuAHQA5wECARcBOQFQAV4BfwGVAbgB2wHnAgoC
            LQJKAm0CkAKzAtYC+QMcAz8DWAN7A6MDuQPbA/wEFQQyBFQEfgSgBK8EuQTQBPIFJQVRBVgFegWVBbQF1gXpBf4GIAY8Bj8GZAZx
            BnwGfwadBr8GwgbmBwgHCgcLBw0HDgcPBxEHEwcVBxcHGQcbBx0HHwchByMHJQcnBykHKgcsBy0HLgcwBzEHMgc7Bz0HPwdBB0MH
            RAdGB0cHSAdKB0wHTgdQB1EHUwdVB1cHWAdZB1oHXAddB18HYQdiB2QHZQdsB3QHgAeCB4QHhgeuB7MHvgfHB80H0AfZB+IH5Qfm
            B+8H9Af7CAMIDggSCBQIFggYCBwIHgggCCIIJAgtCDoISQjoCQMJBQkKCSAJJAkxCTYJOwlRCVUJawAAAAAAAAIBAAAAAAAAAKcA
            AAAAAAAAAAAAAAAAAAl4
            """;

    private static final String APPLE_HTTP_RESPONSE_200 = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGvEBULDCctLjQ1NjdFRkdISUpLTE1RVVlVJG51bGzdDQ4PEBESExQVFhcYGRobHB0eHyAhIiMkJSZfEB9fX25zdXJs
            cmVxdWVzdF9wcm90b19wcm9wX29ial82XxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfM1IkMl8QH19fbnN1cmxyZXF1
            ZXN0X3Byb3RvX3Byb3Bfb2JqXzBSJDNfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial80ViRjbGFzc18QH19fbnN1cmxy
            ZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzFSJDRSJDBfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial81XxAfX19uc3VybHJl
            cXVlc3RfcHJvdG9fcHJvcF9vYmpfMlIkMYASgAcQB4ACEAmACIAUgAUIEAiAAIAGEAHTKBMpJCssV05TLmJhc2VbTlMucmVsYXRp
            dmWAAIAEgANfEClodHRwczovL21lc3UuYXBwbGUuY29tL2Fzc2V0cy9jYXRhbG9nLnhtbNIvMDEyWiRjbGFzc25hbWVYJGNsYXNz
            ZXNVTlNVUkyiMTNYTlNPYmplY3QjQchmsxLe21EQABDI0zg5Ezo/RFdOUy5rZXlzWk5TLm9iamVjdHOkOzw9PoAJgAqAC4AMpEBB
            QkOADYAOgA+AEIARVEV0YWdcQ29udGVudC1UeXBlXkNvbnRlbnQtTGVuZ3RoWF9faGhhYV9fWCJhYmMxMjMiXxAeYXBwbGljYXRp
            b24veG1sOyBjaGFyc2V0PXV0Zi04VDEyMzRfEMQNCg0KWW5Cc2FYTjBNRERUQVFJREJBWUlWRVYwWVdkY1EyOXVkR1Z1ZEMxVWVY
            QmxYa052Ym5SbGJuUXRUR1Z1WjNSb29RVllJbUZpWXpFeU15S2hCMThRSG1Gd2NHeHBZMkYwYVc5dUwzaHRiRHNnWTJoaGNuTmxk
            RDExZEdZdE9LRUpWREV5TXpRSUR4UWhNREk3UFY1Z0FBQUFBQUFBQVFFQUFBQUFBQUFBQ2dBQUFBQUFBQUFBQUFBQUFBQUFBR1U9
            0i8wTk9fEBNOU011dGFibGVEaWN0aW9uYXJ5o05QM1xOU0RpY3Rpb25hcnnSE1JTVFlOUy5zdHJpbmeAE18QD2FwcGxpY2F0aW9u
            L3htbNIvMFZXXxAPTlNNdXRhYmxlU3RyaW5no1ZYM1hOU1N0cmluZ9IvMFpbXxARTlNIVFRQVVJMUmVzcG9uc2WjXF0zXxARTlNI
            VFRQVVJMUmVzcG9uc2VdTlNVUkxSZXNwb25zZQAIABEAGgAkACkAMgA3AEkATABRAFMAawBxAIwArgDQANMA9QD4ARoBIQFDAUYB
            SQFrAY0BkAGSAZQBlgGYAZoBnAGeAaABoQGjAaUBpwGpAbABuAHEAcYByAHKAfYB+wIGAg8CFQIYAiECKgIsAi4CNQI9AkgCTQJP
            AlECUwJVAloCXAJeAmACYgJkAmkCdgKFAo4ClwK4Ar0DhAOJA58DowOwA7UDvwPBA9MD2APqA+4D9wP8BBAEFAQoAAAAAAAAAgEA
            AAAAAAAAXgAAAAAAAAAAAAAAAAAABDY=
            """;

    private static final String APPLE_HTTP_RESPONSE_302 = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGvEBELDCMpKjAxMjM/QEFCQ0RFSVUkbnVsbNsNDg8QERITFBUWFxgZGhscHR4fICEiUiQzViRjbGFzc1IkMV8QH19f
            bnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzRfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8zXxAfX19uc3VybHJl
            cXVlc3RfcHJvdG9fcHJvcF9vYmpfMl8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzFSJDJfEB9fX25zdXJscmVxdWVz
            dF9wcm90b19wcm9wX29ial8wUiQ0UiQwEAmAEBABgAiAB4AGgAUQBYACCBAI0yQOJSYnKFdOUy5iYXNlW05TLnJlbGF0aXZlgACA
            BIADXxAaaHR0cHM6Ly9tZXN1LmFwcGxlLmNvbS9vbGTSKywtLlokY2xhc3NuYW1lWCRjbGFzc2VzVU5TVVJMoi0vWE5TT2JqZWN0
            I0HIZrMS3uQqEAARAS7TNDUONjo+V05TLmtleXNaTlMub2JqZWN0c6M3ODmACYAKgAujOzw9gAyADYAOgA9YX19oaGFhX19YTG9j
            YXRpb25eQ29udGVudC1MZW5ndGhfEJgNCg0KWW5Cc2FYTjBNRERTQVFJREJWaE1iMk5oZEdsdmJsNURiMjUwWlc1MExVeGxibWQw
            YUtFRVh4QVphSFIwY0hNNkx5OWpaRzR0WVhCd2JHVXVZMjl0TDI1bGQ2RUdVVEFJRFJZbEowTkZBQUFBQUFBQUFRRUFBQUFBQUFB
            QUJ3QUFBQUFBQUFBQUFBQUFBQUFBQUVjPV8QGWh0dHBzOi8vY2RuLWFwcGxlLmNvbS9uZXdRMNIrLEZHXxATTlNNdXRhYmxlRGlj
            dGlvbmFyeaNGSC9cTlNEaWN0aW9uYXJ50issSktfEBFOU0hUVFBVUkxSZXNwb25zZaNMTS9fEBFOU0hUVFBVUkxSZXNwb25zZV1O
            U1VSTFJlc3BvbnNlAAgAEQAaACQAKQAyADcASQBMAFEAUwBnAG0AhACHAI4AkQCzANUA9wEZARwBPgFBAUQBRgFIAUoBTAFOAVAB
            UgFUAVYBVwFZAWABaAF0AXYBeAF6AZcBnAGnAbABtgG5AcIBywHNAdAB1wHfAeoB7gHwAfIB9AH4AfoB/AH+AgACCQISAiECvALY
            AtoC3wL1AvkDBgMLAx8DIwM3AAAAAAAAAgEAAAAAAAAATgAAAAAAAAAAAAAAAAAAA0U=
            """;

    private static final String APPLE_HTTP_RESPONSE_404 = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGtCwwjKSowMTIzOzw9QVUkbnVsbNsNDg8QERITFBUWFxgZGhscHR4fICEiUiQzViRjbGFzc1IkMV8QH19fbnN1cmxy
            ZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzRfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8zXxAfX19uc3VybHJlcXVlc3Rf
            cHJvdG9fcHJvcF9vYmpfMl8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzFSJDJfEB9fX25zdXJscmVxdWVzdF9wcm90
            b19wcm9wX29ial8wUiQ0UiQwEAmADBABgAiAB4AGgAUQBYACCBAI0yQOJSYnKFdOUy5iYXNlW05TLnJlbGF0aXZlgACABIADXxAe
            aHR0cHM6Ly9tZXN1LmFwcGxlLmNvbS9taXNzaW5n0issLS5aJGNsYXNzbmFtZVgkY2xhc3Nlc1VOU1VSTKItL1hOU09iamVjdCNB
            yGazEt7qpxAAEQGU0zQ1DjY4OldOUy5rZXlzWk5TLm9iamVjdHOhN4AJoTmACoALWF9faGhhYV9fXxA8DQoNClluQnNhWE4wTURE
            UUNBQUFBQUFBQUFFQkFBQUFBQUFBQUFFQUFBQUFBQUFBQUFBQUFBQUFBQUFK0issPj9fEBNOU011dGFibGVEaWN0aW9uYXJ5oz5A
            L1xOU0RpY3Rpb25hcnnSKyxCQ18QEU5TSFRUUFVSTFJlc3BvbnNlo0RFL18QEU5TSFRUUFVSTFJlc3BvbnNlXU5TVVJMUmVzcG9u
            c2UACAARABoAJAApADIANwBJAEwAUQBTAGEAZwB+AIEAiACLAK0AzwDxARMBFgE4ATsBPgFAAUIBRAFGAUgBSgFMAU4BUAFRAVMB
            WgFiAW4BcAFyAXQBlQGaAaUBrgG0AbcBwAHJAcsBzgHVAd0B6AHqAewB7gHwAfIB+wI6Aj8CVQJZAmYCawJ/AoMClwAAAAAAAAIB
            AAAAAAAAAEYAAAAAAAAAAAAAAAAAAAKl
            """;

    private static final String APPLE_SESSION_CONFIG_BG = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGsCwyxsry9vr/AxsfIVSRudWxs3xBYDQ4PEBESExQVFhcYGRobHB0eHyAhIiMkJSYnKCkqKywtLi8wMTIzNDU2Nzg5
            Ojs8PT4/QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl9gYWJjZGVlZ2VlamVlbW5nZ25wbnJlamVlZXhuZ257fGpuZWVl
            Z4JlZWpuh25nZ2plcmVyamVlZWVyamVqapVlZWVlmm5nZZ1lZ59loWVlZWdqZW5lZW5uZWVqbm5fECRfYWx3YXlzUGVyZm9ybURl
            ZmF1bHRUcnVzdEV2YWx1YXRpb25dX3VzZXNOV0xvYWRlcl8QGV9mb3JjZWROZXR3b3JrU2VydmljZVR5cGVfECNfY2xpZW50SXNO
            b3RFeHBsaWNpdGx5RGlzY3JldGlvbmFyeV8QIV9zZXNzaW9uU2VuZHNMYXVuY2hPbkRlbWFuZEV2ZW50c18QHl9yZXF1aXJlc1N1
            c3RhaW5lZERhdGFEZWxpdmVyeV8QJ19hbGxvd3NIU1RTV2l0aFVudHJ1c3RlZFJvb3RDZXJ0aWZpY2F0ZVpfYWxsb3dzVUNBW19h
            dHNDb250ZXh0XxAiX3NvdXJjZUFwcGxpY2F0aW9uQnVuZGxlSWRlbnRpZmllcl8QF19tdWx0aXBhdGhBbHRlcm5hdGVQb3J0XxAb
            VExTTWF4aW11bVN1cHBvcnRlZFByb3RvY29sXxAlX3NvdXJjZUFwcGxpY2F0aW9uU2Vjb25kYXJ5SWRlbnRpZmllcl8QFUhUVFBB
            ZGRpdGlvbmFsSGVhZGVyc18QGl90bHNUcnVzdFBpbm5pbmdQb2xpY3lOYW1lXxATX25lVHJhY2tlclRDQ1Jlc3VsdF8QFF9hbGxv
            d3NUTFNGYWxzZVN0YXJ0XxAYX2FsbG93c1ZpcnR1YWxJbnRlcmZhY2VzXxAUd2FpdHNGb3JDb25uZWN0aXZpdHlfEBJfZHVldFBy
            ZWF1dGhvcml6ZWRfEB9fZGlzYWJsZUFQV2FrZU9uSWRsZUNvbm5lY3Rpb25zXxAbVExTTWluaW11bVN1cHBvcnRlZFByb3RvY29s
            XxAZc2hhcmVkQ29udGFpbmVySWRlbnRpZmllcl8QE19leHBpcmVkRE5TQmVoYXZpb3JfEB1fY29tcGFuaW9uQXBwQnVuZGxlSWRl
            bnRpZmllcl8QHUhUVFBNYXhpbXVtQ29ubmVjdGlvbnNQZXJIb3N0XxAZdGltZW91dEludGVydmFsRm9yUmVxdWVzdF8QHmFsbG93
            c0NvbnN0cmFpbmVkTmV0d29ya0FjY2Vzc18QIF9zb3VyY2VBcHBsaWNhdGlvbkF1ZGl0VG9rZW5EYXRhXxAUX3BlcmZvcm1zRVZD
            ZXJ0Q2hlY2tfECFfZW5hYmxlT0F1dGhCZWFyZXJUb2tlbkNoYWxsZW5nZXNdX2FsbG93c1RMU0VDSF8QEl90aW1pbmdEYXRhT3B0
            aW9uc1ppZGVudGlmaWVyXxAjc2hvdWxkVXNlRXh0ZW5kZWRCYWNrZ3JvdW5kSWRsZU1vZGVfEBNfYWxsb3dzTXVsdGlwYXRoVENQ
            XxAbX2FsbG93c1RMU1Nlc3Npb25SZXN1bXB0aW9uXxAZY29ubmVjdGlvblByb3h5RGljdGlvbmFyeV8QG19kb3dubG9hZEZpbGVQ
            cm90ZWN0aW9uVHlwZV8QE19jb25uZWN0aW9uUG9vbE5hbWVfEBJOZXR3b3JrU2VydmljZVR5cGVfEBNfZHVldFByZUNsZWFyZWRN
            b2RlXxAkX2lnbm9yZURpZFJlY2VpdmVSZXNwb25zZURpc3Bvc2l0aW9uXxAyX3Jlc3BlY3RzQWxsb3dzQ2VsbHVsYXJBY2Nlc3NG
            b3JEaXNjcmV0aW9uYXJ5VGFza3NfEBNfZW5hYmxlc0w0U0ludGVybmFsXxAYcmVxdWlyZXNETlNTRUNWYWxpZGF0aW9uXxAUX3hw
            Y0FjdGl2aXR5QnVkZ2V0ZWRfEBRhbGxvd3NDZWxsdWxhckFjY2Vzc18QHF9hbGxvd3NJbmRlZmluaXRlQ29ubmVjdGlvbnNfEBlf
            c3VwcG9ydHNBVkFzc2V0RG93bmxvYWRzXxASX2FsbG93c1RDUEZhc3RPcGVuXxAPX3ByZXZlbnRzQXBwU1NPXxAUX2FsbG93c0hU
            VFAzSW50ZXJuYWxfEBhzZXNzaW9uU2VuZHNMYXVuY2hFdmVudHNfEBFfZGlzYWJsZXNOV0xvYWRlcl8QH2FsbG93c0V4cGVuc2l2
            ZU5ldHdvcmtBY2Nlc3NLZXlfEBJfYWxsb3dzVExTRmFsbGJhY2tfEBp0aW1lb3V0SW50ZXJ2YWxGb3JSZXNvdXJjZV8QF19vbkJl
            aGFsZk9mUGFpcmVkRGV2aWNlXxAXX3JlcXVpcmVzUG93ZXJQbHVnZ2VkSW5fEClfaW5mZXJzRGlzY3JldGlvbmFyeUZyb21Pcmln
            aW5hdGluZ0NsaWVudF8QGF9hbGxvd3NUTFNTZXNzaW9uVGlja2V0c1YkY2xhc3NfEBlfd2F0Y2hBcHBCdW5kbGVJZGVudGlmaWVy
            XxAYX1RDUEFkYXB0aXZlV3JpdGVUaW1lb3V0XxArX3Nob3VsZFNraXBQcmVmZXJyZWRDbGllbnRDZXJ0aWZpY2F0ZUxvb2t1cF8Q
            GF9jdXN0b21SZWFkQnVmZmVyVGltZW91dF8QEV9mb3JjZUVuYWJsZVBRVExTXxAVX2N1c3RvbVJlYWRCdWZmZXJTaXplXxAUX2xv
            Z2dpbmdQcml2YWN5TGV2ZWxfEC5fYWxsb3dzUmVzcG9uc2VNb25pdG9yaW5nRHVyaW5nQm9keVRyYW5taXNzaW9uXxASX0lEU01l
            c3NhZ2VUaW1lb3V0XxAmX3ByZXZlbnRzU3lzdGVtSFRUUFByb3h5QXV0aGVudGljYXRpb25fEBlfYWxsb3dzUG93ZXJOYXBTY2hl
            ZHVsaW5nXxAiX3N5c3RlbUNsaWVudE9mUHJpdmF0ZUFjY2Vzc1Rva2Vuc18QF19UQ1BBZGFwdGl2ZVJlYWRUaW1lb3V0XxASX3Jl
            cG9ydHNEYXRhU3RhbGxzXxAiX2FsbG93c1JldHJ5Rm9yQmFja2dyb3VuZERhdGFUYXNrc18QG19hdHRyaWJ1dGVkQnVuZGxlSWRl
            bnRpZmllcl8QI19yZXF1aXJlc1NlY3VyZUhUVFBTUHJveHlDb25uZWN0aW9uXxAfX3ByZXZlbnRzSWRsZVNsZWVwT25jZUNvbm5l
            Y3RlZF8QHF9kaXJlY3RvcnlGb3JEb3dubG9hZGVkRmlsZXNfEB9fd2F0Y2hFeHRlbnNpb25CdW5kbGVJZGVudGlmaWVyXxAVX3By
            b2hpYml0RW5jcnlwdGVkRE5TXxAfX2FsbG93VENQSU9Db25uZWN0aW9uU3RyZWFtVGFza11kaXNjcmV0aW9uYXJ5XxAhX21heGlt
            dW1XYXRjaENlbGx1bGFyVHJhbnNmZXJTaXplXxAZX2F1dGhlbnRpY2F0b3JTdGF0dXNDb2RlcwgIEAAICAkICIAJgACAAIADgAAQ
            AAgJCAgIEASAAIAAEAYjQEaAAAAAAAAJgAAICAiAAggICYAAgAqAAAkICAkICAgICQgJCSNAvCAAAAAAAAgICAiAC4AACCMAAAAA
            AAAAAAgQAggQeAgICAkIgAAICIAAgAAICAmAAIAAXxAhY29tLmFwcGxlLm1vYmlsZWFzc2V0ZC5iYWNrZ3JvdW5k07O0S7W4u1dO
            Uy5rZXlzWk5TLm9iamVjdHOitreABIAForm6gAaAB4AIWFgtQ3VzdG9tWlVzZXItQWdlbnRRMV8QD01vYmlsZUFzc2V0LzEuMNLB
            wsPEWiRjbGFzc25hbWVYJGNsYXNzZXNcTlNEaWN0aW9uYXJ5osPFWE5TT2JqZWN0TxBrYnBsaXN0MDDSAQIDA18QG19BVFNIYXNB
            cHBsZUJ1bmRsZUV4Y2VwdGlvbl8QFk5TQWxsb3dzQXJiaXRyYXJ5TG9hZHMJCQgNK0RFAAAAAAAAAQEAAAAAAAAABQAAAAAAAAAA
            AAAAAAAAAEZfEDROU0ZpbGVQcm90ZWN0aW9uQ29tcGxldGVVbnRpbEZpcnN0VXNlckF1dGhlbnRpY2F0aW9u0sHCycpfEBlOU1VS
            TFNlc3Npb25Db25maWd1cmF0aW9uosvFXxAZTlNVUkxTZXNzaW9uQ29uZmlndXJhdGlvbgAIABEAGgAkACkAMgA3AEkATABRAFMA
            YABmARkBQAFOAWoBkAG0AdUB/wIKAhYCOwJVAnMCmwKzAtAC5gL9AxgDLwNEA2YDhAOgA7YD1gP2BBIEMwRWBG0EkQSfBLQEvwTl
            BPsFGQU1BVMFaQV+BZQFuwXwBgYGIQY4Bk8GbgaKBp8GsQbIBuMG9wcZBy4HSwdlB38HqwfGB80H6QgECDIITQhhCHkIkAjBCNYI
            /wkbCUAJWglvCZQJsgnYCfoKGQo7ClMKdQqDCqcKwwrECsUKxwrICskKygrLCswKzgrQCtIK1ArWCtgK2QraCtsK3ArdCt8K4Qrj
            CuUK7grvCvEK8grzCvQK9gr3CvgK+Qr7Cv0K/wsACwELAgsDCwQLBQsGCwcLCAsJCwoLCwsUCxULFgsXCxgLGgscCx0LJgsnCykL
            KgssCy0LLgsvCzALMQszCzQLNQs3CzkLOgs7CzwLPgtAC2QLawtzC34LgQuDC4ULiAuKC4wLjguXC6ILpAu2C7sLxgvPC9wL3wvo
            DFYMjQySDK4MsQAAAAAAAAIBAAAAAAAAAMwAAAAAAAAAAAAAAAAAAAzN
            """;

    private static final String APPLE_ERROR_999 = """
            YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEI
            CVRyb290gAGqCwwVFiAhIiMkKlUkbnVsbNQNDg8QERITFFZOU0NvZGVaTlNVc2VySW5mb1hOU0RvbWFpblYkY2xhc3MT////////
            /BmAA4ACgAlfEBBOU1VSTEVycm9yRG9tYWlu0xcYEBkcH1dOUy5rZXlzWk5TLm9iamVjdHOiGhuABIAFoh0egAaAB4AIXxAaTlNF
            cnJvckZhaWxpbmdVUkxTdHJpbmdLZXlfEBZOU0xvY2FsaXplZERlc2NyaXB0aW9uXxApaHR0cHM6Ly9tZXN1LmFwcGxlLmNvbS9h
            c3NldHMvY2F0YWxvZy54bWxZY2FuY2VsbGVk0iUmJyhaJGNsYXNzbmFtZVgkY2xhc3Nlc1xOU0RpY3Rpb25hcnmiJylYTlNPYmpl
            Y3TSJSYrLFdOU0Vycm9yoispAAgAEQAaACQAKQAyADcASQBMAFEAUwBeAGQAbQB0AH8AiACPAJgAmgCcAJ4AsQC4AMAAywDOANAA
            0gDVANcA2QDbAPgBEQE9AUcBTAFXAWABbQFwAXkBfgGGAAAAAAAAAgEAAAAAAAAALQAAAAAAAAAAAAAAAAAAAYk=
            """;

    @Test
    public void decodesRealAppleGeneratedRequestsConfigurationsResponsesAndErrors() {
        // 1. Apple GET request with headers + __hhaa__ shadowed metadata
        NsurlSessionArchiveCodec.ArchivedRequest getReq =
                NsurlSessionArchiveCodec.decodeRequest(decodeBase64(APPLE_REQUEST_GET_HEADERS));
        assertEquals(
                URI.create("https://mesu.apple.com/assets/watch/com_apple_MobileAsset_SoftwareUpdate/com_apple_MobileAsset_SoftwareUpdate.xml"),
                getReq.url());
        assertEquals("GET", getReq.method());
        assertEquals(Map.of("User-Agent", "MobileAsset/1.0", "Accept-Encoding", "gzip"), getReq.headers());
        assertNull(getReq.body());
        assertEquals(60.0, getReq.timeoutSeconds(), 0.0);
        assertEquals(1, getReq.cachePolicy());

        // 2. Apple plain GET request ($2 = 16 objects, no HTTP-specific indices)
        NsurlSessionArchiveCodec.ArchivedRequest plainGet =
                NsurlSessionArchiveCodec.decodeRequest(decodeBase64(APPLE_REQUEST_GET_PLAIN));
        assertEquals(URI.create("https://example.invalid/catalog.xml"), plainGet.url());
        assertEquals("GET", plainGet.method());
        assertEquals(Map.of(), plainGet.headers());
        assertNull(plainGet.body());
        assertEquals(60.0, plainGet.timeoutSeconds(), 0.0);
        assertEquals(0, plainGet.cachePolicy());

        // 3. Apple POST request with headers + binary body
        NsurlSessionArchiveCodec.ArchivedRequest postReq =
                NsurlSessionArchiveCodec.decodeRequest(decodeBase64(APPLE_REQUEST_POST_BODY));
        assertEquals(URI.create("https://example.invalid/api/v1/submit"), postReq.url());
        assertEquals("POST", postReq.method());
        assertEquals(
                Map.of("Content-Type", "application/octet-stream", "Content-Length", "4"),
                postReq.headers());
        assertArrayEquals(new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}, postReq.body());
        assertEquals(30.0, postReq.timeoutSeconds(), 0.0);
        assertEquals(0, postReq.cachePolicy());

        // 4. Apple background NSURLSessionConfiguration with private proxy keys
        NsurlSessionArchiveCodec.ArchivedSessionConfiguration cfg =
                NsurlSessionArchiveCodec.decodeSessionConfiguration(decodeBase64(APPLE_SESSION_CONFIG_BG));
        assertEquals("com.apple.mobileassetd.background", cfg.identifier());
        assertTrue(cfg.discretionary());
        assertTrue(cfg.requiresSustainedDataDelivery());
        assertTrue(cfg.ignoreDidReceiveResponseDisposition());
        assertEquals(120L, cfg.idsMessageTimeout());
        assertEquals(45.0, cfg.timeoutIntervalForRequest(), 0.0);
        assertEquals(7200.0, cfg.timeoutIntervalForResource(), 0.0);
        assertEquals(Map.of("User-Agent", "MobileAsset/1.0", "X-Custom", "1"), cfg.httpAdditionalHeaders());

        // 5. Apple NSHTTPURLResponse 200, 302, 404
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp200 =
                NsurlSessionArchiveCodec.decodeHttpResponse(decodeBase64(APPLE_HTTP_RESPONSE_200));
        assertEquals(URI.create("https://mesu.apple.com/assets/catalog.xml"), resp200.url());
        assertEquals(200, resp200.statusCode());
        assertEquals("application/xml", resp200.mimeType());
        assertEquals("utf-8", resp200.textEncodingName());
        assertEquals(1234L, resp200.expectedContentLength());
        assertEquals(
                Map.of(
                        "Etag", "\"abc123\"",
                        "Content-Type", "application/xml; charset=utf-8",
                        "Content-Length", "1234"),
                resp200.headers());

        NsurlSessionArchiveCodec.ArchivedHttpResponse resp302 =
                NsurlSessionArchiveCodec.decodeHttpResponse(decodeBase64(APPLE_HTTP_RESPONSE_302));
        assertEquals(302, resp302.statusCode());
        assertEquals("https://cdn-apple.com/new", resp302.headers().get("Location"));
        assertEquals(0L, resp302.expectedContentLength());

        NsurlSessionArchiveCodec.ArchivedHttpResponse resp404 =
                NsurlSessionArchiveCodec.decodeHttpResponse(decodeBase64(APPLE_HTTP_RESPONSE_404));
        assertEquals(404, resp404.statusCode());
        assertEquals(Map.of(), resp404.headers());
        assertEquals(-1L, resp404.expectedContentLength());

        // 6. Apple NSError (-999)
        NsurlSessionArchiveCodec.ArchivedError err999 =
                NsurlSessionArchiveCodec.decodeError(decodeBase64(APPLE_ERROR_999));
        assertEquals("NSURLErrorDomain", err999.domain());
        assertEquals(-999L, err999.code());
        assertEquals("cancelled", err999.localizedDescription());
        assertEquals("https://mesu.apple.com/assets/catalog.xml", err999.failingUrl());
    }

    @Test
    public void decodesWatchOs5WrappedRequestRelativeBaseUrlShadowedHeadersAndLegacyVersions() {
        // WatchOS 5 style archive: NS.base + NS.relative, NSMutableString method/headers,
        // NSMutableData body, __hhaa__ shadowed header metadata, and archiveVersion 8 (21 objects).
        byte[] watchOs5V8 = buildSyntheticLegacyRequestArchive(
                8L,
                21L,
                17,
                18,
                19,
                "https://mesu.apple.com/assets/watch/",
                "sub/catalog.xml?v=1",
                "PUT",
                new byte[] {0x01, 0x02, 0x03},
                true);
        NsurlSessionArchiveCodec.ArchivedRequest decodedV8 =
                NsurlSessionArchiveCodec.decodeRequest(watchOs5V8);
        assertEquals(URI.create("https://mesu.apple.com/assets/watch/sub/catalog.xml?v=1"), decodedV8.url());
        assertEquals("PUT", decodedV8.method());
        assertEquals(Map.of("User-Agent", "watchOS/5.3"), decodedV8.headers());
        assertArrayEquals(new byte[] {0x01, 0x02, 0x03}, decodedV8.body());

        // Archive version 7 (20 objects: method=16, headers=17, body=18)
        byte[] watchOsV7 = buildSyntheticLegacyRequestArchive(
                7L,
                20L,
                16,
                17,
                18,
                null,
                "http://mesu.apple.com/assets/catalog.xml",
                "HEAD",
                null,
                false);
        NsurlSessionArchiveCodec.ArchivedRequest decodedV7 =
                NsurlSessionArchiveCodec.decodeRequest(watchOsV7);
        assertEquals(URI.create("http://mesu.apple.com/assets/catalog.xml"), decodedV7.url());
        assertEquals("HEAD", decodedV7.method());
        assertNull(decodedV7.body());
    }

    @Test
    public void sessionConfigurationMissingKeysFallBackToAppleDefaults() {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        LinkedHashMap<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("$class", new AppleBinaryPropertyList.Uid(2));
        objects.add(cfg);
        objects.add(classDescriptor("NSURLSessionConfiguration", List.of("NSURLSessionConfiguration", "NSObject")));
        byte[] minimal = wrapKeyedArchive(objects, 1);

        NsurlSessionArchiveCodec.ArchivedSessionConfiguration decoded =
                NsurlSessionArchiveCodec.decodeSessionConfiguration(minimal);
        assertNull(decoded.identifier());
        assertFalse(decoded.discretionary());
        assertFalse(decoded.requiresSustainedDataDelivery());
        assertFalse(decoded.ignoreDidReceiveResponseDisposition());
        assertEquals(NsurlSessionArchiveCodec.DEFAULT_IDS_MESSAGE_TIMEOUT, decoded.idsMessageTimeout());
        assertEquals(NsurlSessionArchiveCodec.DEFAULT_TIMEOUT_FOR_REQUEST, decoded.timeoutIntervalForRequest(), 0.0);
        assertEquals(NsurlSessionArchiveCodec.DEFAULT_TIMEOUT_FOR_RESOURCE, decoded.timeoutIntervalForResource(), 0.0);
        assertEquals(Map.of(), decoded.httpAdditionalHeaders());
    }

    @Test
    public void decodesAdditionalPropertiesForNullEmptyNsNullAndSafeDictionary() {
        assertEquals(Map.of(), NsurlSessionArchiveCodec.decodeAdditionalProperties(null));
        assertEquals(Map.of(), NsurlSessionArchiveCodec.decodeAdditionalProperties(new byte[0]));

        // Archive with root -> $null (UID 0)
        byte[] nullArchive = wrapKeyedArchive(List.of("$null"), 0);
        assertEquals(Map.of(), NsurlSessionArchiveCodec.decodeAdditionalProperties(nullArchive));

        // Archive with root -> NSNull
        List<Object> nsNullObjs = new ArrayList<>();
        nsNullObjs.add("$null");
        nsNullObjs.add(Map.of("$class", new AppleBinaryPropertyList.Uid(2)));
        nsNullObjs.add(classDescriptor("NSNull", List.of("NSNull", "NSObject")));
        assertEquals(Map.of(), NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(nsNullObjs, 1)));

        // Populated safe NSDictionary from encodeErrorUserInfo
        byte[] encodedUi = NsurlSessionArchiveCodec.encodeErrorUserInfo("offline", "https://mesu.apple.com/x");
        Map<String, Object> decodedUi = NsurlSessionArchiveCodec.decodeAdditionalProperties(encodedUi);
        assertEquals(
                Map.of(
                        "NSLocalizedDescription", "offline",
                        "NSErrorFailingURLStringKey", "https://mesu.apple.com/x"),
                decodedUi);

        // Reject arbitrary unexpected ObjC class inside additionalProperties
        List<Object> evilObjs = new ArrayList<>();
        evilObjs.add("$null");
        evilObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(5)));
        evilObjs.add("key");
        evilObjs.add(Map.of("$class", new AppleBinaryPropertyList.Uid(4)));
        evilObjs.add(classDescriptor("NSAppleScript", List.of("NSAppleScript", "NSObject")));
        evilObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(evilObjs, 1)));
    }

    @Test
    public void roundTripsEncodedRequestsResponsesErrorsUserInfoAndTaskInfoStructure() {
        for (String method : List.of("GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")) {
            byte[] body = "POST".equals(method) ? new byte[] {1, 2, 3, 4}
                    : ("PUT".equals(method) ? new byte[0] : null);
            Map<String, String> headers = "GET".equals(method)
                    ? Map.of()
                    : Map.of("User-Agent", "Bridge/1.0", "X-Empty", "");
            NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("https://mesu.apple.com/assets/" + method.toLowerCase(Locale.ROOT)),
                    method,
                    headers,
                    body,
                    45.5,
                    1);
            byte[] encoded = NsurlSessionArchiveCodec.encodeRequest(req);
            NsurlSessionArchiveCodec.ArchivedRequest decoded = NsurlSessionArchiveCodec.decodeRequest(encoded);
            assertEquals(req, decoded);
        }

        // HTTP responses (200, 302, 404, unknown length -1, explicit textEncodingName)
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp200 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://mesu.apple.com/assets/catalog.xml"),
                200,
                "HTTP/1.1",
                Map.of("Content-Type", "application/xml; charset=utf-8", "Content-Length", "1234", "ETag", "\"v1\""),
                "application/xml",
                1234L,
                "utf-8",
                818767000.25);
        byte[] encodedResp200 = NsurlSessionArchiveCodec.encodeHttpResponse(resp200);
        assertEquals(resp200, NsurlSessionArchiveCodec.decodeHttpResponse(encodedResp200));
        // Verify watchOS 5.3 / iOS 12 backward-compatible NSHTTPURLResponse ($3 == 8L, no $4).
        @SuppressWarnings("unchecked")
        Map<String, Object> resp200Plist = (Map<String, Object>) AppleBinaryPropertyList.decode(encodedResp200);
        @SuppressWarnings("unchecked")
        List<Object> resp200Objs = (List<Object>) resp200Plist.get("$objects");
        @SuppressWarnings("unchecked")
        Map<String, Object> resp200Root = (Map<String, Object>) resp200Objs.get(1);
        assertEquals(Long.valueOf(8L), resp200Root.get("$3"));
        assertFalse("NSHTTPURLResponse v8 must omit $4 for watchOS 5.3 compatibility", resp200Root.containsKey("$4"));

        NsurlSessionArchiveCodec.ArchivedHttpResponse resp404 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("http://mesu.apple.com/missing"),
                404,
                "HTTP/1.1",
                Map.of(),
                null,
                -1L,
                null,
                818767001.0);
        assertEquals(resp404, NsurlSessionArchiveCodec.decodeHttpResponse(
                NsurlSessionArchiveCodec.encodeHttpResponse(resp404)));

        // Errors (-999 and -1009)
        NsurlSessionArchiveCodec.ArchivedError err1009 = new NsurlSessionArchiveCodec.ArchivedError(
                "NSURLErrorDomain",
                -1009L,
                "The Internet connection appears to be offline.",
                "https://mesu.apple.com/assets/catalog.xml");
        assertEquals(err1009, NsurlSessionArchiveCodec.decodeError(
                NsurlSessionArchiveCodec.encodeError(err1009)));

        // Empty error userInfo dictionary
        assertEquals(
                Map.of(),
                NsurlSessionArchiveCodec.decodeAdditionalProperties(
                        NsurlSessionArchiveCodec.encodeErrorUserInfo(null, "")));

        // Structural verification of encoded __NSCFURLSessionTaskInfo
        UUID taskUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        NsurlSessionArchiveCodec.ArchivedRequest origReq = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://mesu.apple.com/assets/catalog.xml"),
                "GET",
                Map.of("User-Agent", "MobileAsset/1.0"),
                null,
                60.0,
                0);
        NsurlSessionArchiveCodec.ArchivedTaskInfo taskInfo = new NsurlSessionArchiveCodec.ArchivedTaskInfo(
                7L,
                NsurlSessionArchiveCodec.TASK_KIND_DATA,
                818767000.5,
                NsurlSessionArchiveCodec.TASK_STATE_COMPLETED,
                0L,
                "catalog fetch",
                origReq,
                origReq,
                resp200,
                err1009,
                "com.apple.mobileassetd",
                "com.apple.mobileassetd.background",
                taskUuid,
                1234L,
                0L,
                0L,
                1234L);
        byte[] encodedTaskInfo = NsurlSessionArchiveCodec.encodeTaskInfo(taskInfo);
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) AppleBinaryPropertyList.decode(encodedTaskInfo);
        assertEquals("NSKeyedArchiver", root.get("$archiver"));
        assertEquals(Long.valueOf(100000L), root.get("$version"));
        @SuppressWarnings("unchecked")
        List<Object> objs = (List<Object>) root.get("$objects");
        @SuppressWarnings("unchecked")
        Map<String, Object> ti = (Map<String, Object>) objs.get(1);
        assertEquals(Long.valueOf(7L), ti.get("identifier"));
        assertEquals(Long.valueOf(2L), ti.get("taskKind"));
        assertEquals(Double.valueOf(818767000.5), ti.get("creationTime"));
        assertEquals(Long.valueOf(3L), ti.get("state"));
        assertEquals(Long.valueOf(0L), ti.get("suspendCount"));
        assertEquals(Long.valueOf(1234L), ti.get("countOfBytesReceived"));
        assertEquals(Long.valueOf(0L), ti.get("countOfBytesSent"));
        assertEquals(Long.valueOf(0L), ti.get("countOfBytesExpectedToSend"));
        assertEquals(Long.valueOf(1234L), ti.get("countOfBytesExpectedToReceive"));
        AppleBinaryPropertyList.Uid legacyUuidUid = (AppleBinaryPropertyList.Uid) ti.get("uniqueIdentifier");
        assertEquals(taskUuid.toString().toUpperCase(Locale.ROOT), objs.get(legacyUuidUid.value()));
        AppleBinaryPropertyList.Uid uuidUid = (AppleBinaryPropertyList.Uid) ti.get("uniqueIdentifierUUID");
        @SuppressWarnings("unchecked")
        Map<String, Object> uuidDict = (Map<String, Object>) objs.get(uuidUid.value());
        byte[] rawUuid = (byte[]) uuidDict.get("NS.uuidbytes");
        ByteBuffer bb = ByteBuffer.wrap(rawUuid);
        assertEquals(taskUuid, new UUID(bb.getLong(), bb.getLong()));
    }

    @Test
    public void rejectsUnsafeOrMalformedArchivesAndRedactsSensitiveFields() {
        // Invalid URI schemes
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("file:///etc/passwd"), "GET", Map.of(), null, 60.0, 0));
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("ftp://example.invalid/a"), "GET", Map.of(), null, 60.0, 0));
        // Unsupported method
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/a"), "TRACE", Map.of(), null, 60.0, 0));
        // CRLF header injection, duplicate case-insensitive header, forbidden __hhaa__
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/a"), "GET", Map.of("X-Test", "ok\r\nEvil: 1"), null, 60.0, 0));
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/a"), "GET", Map.of("Accept", "a", "accept", "b"), null, 60.0, 0));
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/a"), "GET", Map.of("__hhaa__", "x"), null, 60.0, 0));
        // Bad timeout / cachePolicy / statusCode
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/a"), "GET", Map.of(), null, 0.0, 0));
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/a"), "GET", Map.of(), null, Double.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/a"), "GET", Map.of(), null, 60.0, 6));
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://example.invalid/a"), 99, "HTTP/1.1", Map.of(), null, -1L, null));
        assertThrows(IllegalArgumentException.class, () -> new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://example.invalid/a"), 600, "HTTP/1.1", Map.of(), null, -1L, null));

        // Corrupt / wrong class archives
        assertThrows(IllegalArgumentException.class, () -> NsurlSessionArchiveCodec.decodeRequest(null));
        assertThrows(IllegalArgumentException.class, () -> NsurlSessionArchiveCodec.decodeRequest(new byte[] {1, 2, 3}));
        assertThrows(IllegalArgumentException.class, () -> NsurlSessionArchiveCodec.decodeRequest(
                decodeBase64(APPLE_ERROR_999)));
        assertThrows(IllegalArgumentException.class, () -> NsurlSessionArchiveCodec.decodeSessionConfiguration(
                decodeBase64(APPLE_REQUEST_GET_PLAIN)));

        // Defensive clone on ArchivedRequest.body() and zero-PII toString()
        byte[] secretBody = "secret-token-body".getBytes(StandardCharsets.UTF_8);
        NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/private?token=SECRET123"),
                "POST",
                Map.of("Authorization", "Bearer SECRET_TOKEN"),
                secretBody,
                30.0,
                0);
        secretBody[0] = 'X';
        assertEquals('s', (char) req.body()[0]);
        String str = req.toString();
        assertFalse(str.contains("SECRET123"));
        assertFalse(str.contains("SECRET_TOKEN"));
        assertFalse(str.contains("example.invalid"));
    }

    @Test
    public void appleBinaryPropertyListUsesTwoByteReferencesAt256Objects() {
        // 1 array node + 255 string nodes = exactly 256 bplist objects.
        // Apple CoreFoundation CFBinaryPList requires 2-byte object refs at 256 objects.
        List<Object> items = new ArrayList<>(255);
        for (int i = 0; i < 255; i++) {
            items.add("v" + i);
        }
        byte[] encoded = AppleBinaryPropertyList.encode(items);
        int trailerOffset = encoded.length - 32;
        int refSize = encoded[trailerOffset + 7] & 0xff;
        long objectCount = ByteBuffer.wrap(encoded, trailerOffset + 8, 8).getLong();
        assertEquals(256L, objectCount);
        assertEquals(2, refSize);
        assertEquals(items, AppleBinaryPropertyList.decode(encoded));
    }

    @Test
    public void liveMacOsCfNetworkSecureUnarchiverVerifiesAllFourEncodedArchiveTypes() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Assume.assumeTrue("Live Apple CFNetwork verification runs on macOS", os.contains("mac"));
        Assume.assumeTrue("Swift toolchain required for live CFNetwork check", new File("/usr/bin/swift").canExecute());

        // 1. Encoded NSURLRequest variants (GET headers, plain GET, POST body, >64 KiB POST body with offsetSize==4)
        NsurlSessionArchiveCodec.ArchivedRequest reqGet = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://mesu.apple.com/assets/watch/catalog.xml"),
                "GET",
                Map.of("User-Agent", "MobileAsset/1.0", "Accept-Encoding", "gzip"),
                null,
                60.0,
                1);
        NsurlSessionArchiveCodec.ArchivedRequest reqPost = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/api/upload"),
                "POST",
                Map.of("Content-Type", "application/octet-stream", "X-Trace", "ok"),
                new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE},
                30.0,
                0);
        byte[] largeBody = new byte[70 * 1024];
        for (int i = 0; i < largeBody.length; i++) {
            largeBody[i] = (byte) ((i * 31 + 7) & 0xff);
        }
        NsurlSessionArchiveCodec.ArchivedRequest reqLargePost = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/api/upload-large"),
                "POST",
                Map.of("Content-Type", "application/octet-stream"),
                largeBody,
                45.0,
                0);
        byte[] encodedLargePost = NsurlSessionArchiveCodec.encodeRequest(reqLargePost);
        assertEquals(4, encodedLargePost[encodedLargePost.length - 32 + 6] & 0xff);

        // 2. Encoded NSHTTPURLResponse variants (200 full, 302 redirect, 404 empty, 200 unknown length)
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp200 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://mesu.apple.com/assets/watch/catalog.xml"),
                200,
                "HTTP/1.1",
                Map.of("Content-Type", "application/xml; charset=utf-8", "Content-Length", "1234", "ETag", "\"etag-1\""),
                "application/xml",
                1234L,
                "utf-8",
                818767000.5);
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp302 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://mesu.apple.com/old"),
                302,
                "HTTP/1.1",
                Map.of("Location", "https://cdn-apple.com/new", "Content-Length", "0"),
                null,
                0L,
                null,
                818767001.0);
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp404 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://mesu.apple.com/missing"),
                404,
                "HTTP/1.1",
                Map.of(),
                null,
                -1L,
                null,
                818767002.0);

        // 3. Encoded __NSCFURLSessionTaskInfo (full completed with error AND running minimal)
        UUID taskUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        NsurlSessionArchiveCodec.ArchivedError err999 = new NsurlSessionArchiveCodec.ArchivedError(
                "NSURLErrorDomain",
                -999L,
                "cancelled",
                "https://mesu.apple.com/assets/watch/catalog.xml");
        NsurlSessionArchiveCodec.ArchivedTaskInfo taskCompleted = new NsurlSessionArchiveCodec.ArchivedTaskInfo(
                7L,
                NsurlSessionArchiveCodec.TASK_KIND_DATA,
                818767000.5,
                NsurlSessionArchiveCodec.TASK_STATE_COMPLETED,
                0L,
                "fetch catalog",
                reqGet,
                reqPost,
                resp200,
                err999,
                "com.apple.mobileassetd",
                "com.apple.mobileassetd.background",
                taskUuid,
                1234L,
                4L,
                4L,
                1234L);
        NsurlSessionArchiveCodec.ArchivedTaskInfo taskRunning = new NsurlSessionArchiveCodec.ArchivedTaskInfo(
                8L,
                NsurlSessionArchiveCodec.TASK_KIND_DATA,
                818767010.0,
                NsurlSessionArchiveCodec.TASK_STATE_RUNNING,
                1L,
                null,
                reqGet,
                reqGet,
                null,
                null,
                "com.apple.mobileassetd",
                "com.apple.mobileassetd.background",
                null,
                0L,
                0L,
                0L,
                -1L);

        // 4. Encoded ErrorUserInfo NSDictionary & standalone NSError (-1009)
        byte[] errUserInfoBytes = NsurlSessionArchiveCodec.encodeErrorUserInfo(
                "The Internet connection appears to be offline.",
                "https://mesu.apple.com/assets/watch/catalog.xml");
        byte[] err1009Bytes = NsurlSessionArchiveCodec.encodeError(
                new NsurlSessionArchiveCodec.ArchivedError(
                        "NSURLErrorDomain",
                        -1009L,
                        "The Internet connection appears to be offline.",
                        "https://mesu.apple.com/assets/watch/catalog.xml"));

        Base64.Encoder b64 = Base64.getEncoder();
        String swiftScript = """
                import Foundation

                func require(_ cond: Bool, _ msg: String) {
                    if !cond {
                        fputs("FAIL: \\(msg)\\n", stderr)
                        exit(1)
                    }
                }

                func unarchive<T: NSObject & NSSecureCoding>(_ cls: T.Type, _ b64: String) -> T {
                    let data = Data(base64Encoded: b64)!
                    let u = try! NSKeyedUnarchiver(forReadingFrom: data)
                    u.requiresSecureCoding = true
                    let obj = u.decodeObject(of: cls, forKey: NSKeyedArchiveRootObjectKey)
                    u.finishDecoding()
                    require(u.error == nil, "Unarchiver error for \\(cls): \\(String(describing: u.error))")
                    require(obj != nil, "Nil decoded object for \\(cls)")
                    return obj!
                }

                // 1a. NSURLRequest GET
                let reqGet = unarchive(NSURLRequest.self, "%s")
                require(reqGet.url?.absoluteString == "https://mesu.apple.com/assets/watch/catalog.xml", "reqGet url")
                require(reqGet.httpMethod == "GET", "reqGet method")
                require(reqGet.timeoutInterval == 60.0, "reqGet timeout")
                require(reqGet.cachePolicy == .reloadIgnoringLocalCacheData, "reqGet cachePolicy")
                require(reqGet.value(forHTTPHeaderField: "User-Agent") == "MobileAsset/1.0", "reqGet UA")
                require(reqGet.value(forHTTPHeaderField: "Accept-Encoding") == "gzip", "reqGet AE")
                require(reqGet.httpBody == nil, "reqGet body nil")

                // 1b. NSURLRequest POST with body
                let reqPost = unarchive(NSURLRequest.self, "%s")
                require(reqPost.url?.absoluteString == "https://example.invalid/api/upload", "reqPost url")
                require(reqPost.httpMethod == "POST", "reqPost method")
                require(reqPost.timeoutInterval == 30.0, "reqPost timeout")
                require(reqPost.cachePolicy == .useProtocolCachePolicy, "reqPost cachePolicy")
                require(reqPost.value(forHTTPHeaderField: "Content-Type") == "application/octet-stream", "reqPost CT")
                require(reqPost.value(forHTTPHeaderField: "X-Trace") == "ok", "reqPost X-Trace")
                require(reqPost.httpBody == Data([0xCA, 0xFE, 0xBA, 0xBE]), "reqPost body")

                // 1c. NSURLRequest > 64 KiB POST body (bplist offsetSize == 4)
                let reqLargePost = unarchive(NSURLRequest.self, "%s")
                require(reqLargePost.url?.absoluteString == "https://example.invalid/api/upload-large", "reqLargePost url")
                require(reqLargePost.httpMethod == "POST", "reqLargePost method")
                require(reqLargePost.httpBody?.count == 71680, "reqLargePost body count")
                require(reqLargePost.httpBody?[0] == 7 && reqLargePost.httpBody?[71679] == UInt8((71679 * 31 + 7) & 0xff), "reqLargePost body bytes")

                // 2a. NSHTTPURLResponse 200
                let resp200 = unarchive(HTTPURLResponse.self, "%s")
                require(resp200.url?.absoluteString == "https://mesu.apple.com/assets/watch/catalog.xml", "resp200 url")
                require(resp200.statusCode == 200, "resp200 status")
                require(resp200.mimeType == "application/xml", "resp200 mime")
                require(resp200.textEncodingName == "utf-8", "resp200 encoding")
                require(resp200.expectedContentLength == 1234, "resp200 expectedLen")
                require(resp200.value(forHTTPHeaderField: "ETag") == "\\"etag-1\\"", "resp200 ETag")

                // 2b. NSHTTPURLResponse 302
                let resp302 = unarchive(HTTPURLResponse.self, "%s")
                require(resp302.statusCode == 302, "resp302 status")
                require(resp302.value(forHTTPHeaderField: "Location") == "https://cdn-apple.com/new", "resp302 Location")
                require(resp302.expectedContentLength == 0, "resp302 expectedLen")

                // 2c. NSHTTPURLResponse 404 minimal
                let resp404 = unarchive(HTTPURLResponse.self, "%s")
                require(resp404.statusCode == 404, "resp404 status")
                require(resp404.expectedContentLength == -1, "resp404 expectedLen")
                require(resp404.allHeaderFields.isEmpty, "resp404 headers empty")

                // 3a. __NSCFURLSessionTaskInfo completed
                let tiCls = NSClassFromString("__NSCFURLSessionTaskInfo") as! NSObject.Type
                func unarchiveTaskInfo(_ b64: String) -> NSObject {
                    let data = Data(base64Encoded: b64)!
                    let u = try! NSKeyedUnarchiver(forReadingFrom: data)
                    u.requiresSecureCoding = true
                    let obj = u.decodeObject(of: [tiCls], forKey: NSKeyedArchiveRootObjectKey) as? NSObject
                    u.finishDecoding()
                    require(u.error == nil, "TaskInfo unarchiver error: \\(String(describing: u.error))")
                    require(obj != nil, "TaskInfo nil")
                    return obj!
                }
                let ti = unarchiveTaskInfo("%s")
                require((ti.value(forKey: "identifier") as! UInt) == 7, "ti identifier")
                require((ti.value(forKey: "taskKind") as! UInt) == 2, "ti taskKind")
                require((ti.value(forKey: "creationTime") as! Double) == 818767000.5, "ti creationTime")
                require((ti.value(forKey: "state") as! Int) == 3, "ti state")
                require((ti.value(forKey: "suspendCount") as! UInt) == 0, "ti suspendCount")
                require((ti.value(forKey: "taskDescription") as! String) == "fetch catalog", "ti desc")
                require((ti.value(forKey: "bundleID") as! String) == "com.apple.mobileassetd", "ti bundleID")
                require((ti.value(forKey: "sessionID") as! String) == "com.apple.mobileassetd.background", "ti sessionID")
                require((ti.value(forKey: "uniqueIdentifier") as! UUID).uuidString == "11111111-2222-3333-4444-555555555555", "ti uuid")
                require((ti.value(forKey: "countOfBytesReceived") as! Int64) == 1234, "ti rx")
                require((ti.value(forKey: "countOfBytesSent") as! Int64) == 4, "ti tx")
                require((ti.value(forKey: "countOfBytesExpectedToSend") as! Int64) == 4, "ti expTx")
                require((ti.value(forKey: "countOfBytesExpectedToReceive") as! Int64) == 1234, "ti expRx")
                require((ti.value(forKey: "originalRequest") as! URLRequest).url?.absoluteString == "https://mesu.apple.com/assets/watch/catalog.xml", "ti origReq")
                require((ti.value(forKey: "currentRequest") as! URLRequest).httpMethod == "POST", "ti currReq")
                require((ti.value(forKey: "response") as! HTTPURLResponse).statusCode == 200, "ti resp")
                let tiErr = ti.value(forKey: "error") as! NSError
                require(tiErr.domain == NSURLErrorDomain, "ti err domain")
                require(tiErr.code == -999, "ti err code")
                require(tiErr.localizedDescription == "cancelled", "ti err desc")
                require((tiErr.userInfo[NSURLErrorFailingURLStringErrorKey] as? String) == "https://mesu.apple.com/assets/watch/catalog.xml", "ti err failingUrl")

                // 3b. __NSCFURLSessionTaskInfo running (nullable response/error/uuid, expectedToReceive=-1)
                let tiRun = unarchiveTaskInfo("%s")
                require((tiRun.value(forKey: "identifier") as! UInt) == 8, "tiRun identifier")
                require((tiRun.value(forKey: "taskKind") as! UInt) == 2, "tiRun taskKind")
                require((tiRun.value(forKey: "state") as! Int) == 0, "tiRun state")
                require((tiRun.value(forKey: "suspendCount") as! UInt) == 1, "tiRun suspendCount")
                require((tiRun.value(forKey: "countOfBytesExpectedToReceive") as! Int64) == -1, "tiRun expRx -1")
                require(tiRun.value(forKey: "response") == nil, "tiRun resp nil")
                require(tiRun.value(forKey: "error") == nil, "tiRun err nil")

                // 4a. ErrorUserInfo NSDictionary
                let uiData = Data(base64Encoded: "%s")!
                let uiU = try! NSKeyedUnarchiver(forReadingFrom: uiData)
                uiU.requiresSecureCoding = true
                let ui = uiU.decodeObject(of: [NSDictionary.self, NSString.self], forKey: NSKeyedArchiveRootObjectKey) as? NSDictionary
                uiU.finishDecoding()
                require(uiU.error == nil, "userInfo error: \\(String(describing: uiU.error))")
                require(ui != nil, "userInfo nil")
                require((ui![NSLocalizedDescriptionKey] as? String) == "The Internet connection appears to be offline.", "ui desc")
                require((ui![NSURLErrorFailingURLStringErrorKey] as? String) == "https://mesu.apple.com/assets/watch/catalog.xml", "ui failingUrl")

                // 4b. Standalone NSError (-1009)
                let err1009 = unarchive(NSError.self, "%s")
                require(err1009.domain == NSURLErrorDomain, "err1009 domain")
                require(err1009.code == -1009, "err1009 code")
                require(err1009.localizedDescription == "The Internet connection appears to be offline.", "err1009 desc")
                require((err1009.userInfo[NSURLErrorFailingURLStringErrorKey] as? String) == "https://mesu.apple.com/assets/watch/catalog.xml", "err1009 failingUrl")

                print("CFNETWORK_SECURE_UNARCHIVE_ALL_PASS")
                """.formatted(
                b64.encodeToString(NsurlSessionArchiveCodec.encodeRequest(reqGet)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeRequest(reqPost)),
                b64.encodeToString(encodedLargePost),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeHttpResponse(resp200)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeHttpResponse(resp302)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeHttpResponse(resp404)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeTaskInfo(taskCompleted)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeTaskInfo(taskRunning)),
                b64.encodeToString(errUserInfoBytes),
                b64.encodeToString(err1009Bytes));

        Process process = new ProcessBuilder("/usr/bin/swift", "-")
                .redirectErrorStream(true)
                .start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(swiftScript.getBytes(StandardCharsets.UTF_8));
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue("Swift CFNetwork verifier timed out", process.waitFor(30, TimeUnit.SECONDS));
        assertEquals("Swift CFNetwork verifier failed: " + output, 0, process.exitValue());
        assertTrue("Expected pass marker in output: " + output, output.contains("CFNETWORK_SECURE_UNARCHIVE_ALL_PASS"));
    }

    @Test
    public void rejectsCyclicUidGraphsAndAmplificationBombs() {
        // 1. Cyclic NSDictionary (self-referencing UID 1 -> UID 1)
        List<Object> dictCycleObjs = new ArrayList<>();
        dictCycleObjs.add("$null");
        dictCycleObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(1)),
                "$class", new AppleBinaryPropertyList.Uid(3)));
        dictCycleObjs.add("self");
        dictCycleObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        IllegalArgumentException dictCycleErr = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(dictCycleObjs, 1)));
        assertTrue(dictCycleErr.getMessage().contains("cycle"));

        // 2. Cyclic NSArray (UID 3 -> UID 3)
        List<Object> arrayCycleObjs = new ArrayList<>();
        arrayCycleObjs.add("$null");
        arrayCycleObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(4)));
        arrayCycleObjs.add("arr");
        arrayCycleObjs.add(Map.of(
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(5)));
        arrayCycleObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        arrayCycleObjs.add(classDescriptor("NSArray", List.of("NSArray", "NSObject")));
        IllegalArgumentException arrayCycleErr = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(arrayCycleObjs, 1)));
        assertTrue(arrayCycleErr.getMessage().contains("cycle"));

        // 3. Cyclic NSURL via NS.base (UID 3 -> NS.base = UID 4 -> NS.base = UID 3)
        List<Object> urlCycleObjs = new ArrayList<>();
        urlCycleObjs.add("$null");
        urlCycleObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(6)));
        urlCycleObjs.add("url");
        urlCycleObjs.add(Map.of(
                "NS.base", new AppleBinaryPropertyList.Uid(4),
                "NS.relative", new AppleBinaryPropertyList.Uid(5),
                "$class", new AppleBinaryPropertyList.Uid(7)));
        urlCycleObjs.add(Map.of(
                "NS.base", new AppleBinaryPropertyList.Uid(3),
                "NS.relative", new AppleBinaryPropertyList.Uid(5),
                "$class", new AppleBinaryPropertyList.Uid(7)));
        urlCycleObjs.add("https://example.invalid/loop");
        urlCycleObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        urlCycleObjs.add(classDescriptor("NSURL", List.of("NSURL", "NSObject")));
        IllegalArgumentException urlCycleErr = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(urlCycleObjs, 1)));
        assertTrue(urlCycleErr.getMessage().contains("cycle"));

        // 4. Cyclic NSString wrapper (NS.string points to wrapper itself)
        List<Object> strCycleObjs = new ArrayList<>();
        strCycleObjs.add("$null");
        strCycleObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(4)));
        strCycleObjs.add("str");
        strCycleObjs.add(Map.of(
                "NS.string", new AppleBinaryPropertyList.Uid(3),
                "$class", new AppleBinaryPropertyList.Uid(5)));
        strCycleObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        strCycleObjs.add(classDescriptor("NSMutableString", List.of("NSMutableString", "NSString", "NSObject")));
        IllegalArgumentException strCycleErr = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(strCycleObjs, 1)));
        assertTrue(strCycleErr.getMessage().contains("cycle"));

        // 5. DAG NSArray exponential amplification ("billion laughs") bomb:
        //    6 levels x 16 fanout = 16^6 = 16,777,216 virtual leaves in ~400 bytes, depth 6 <= MAX_GRAPH_DEPTH.
        List<Object> dagObjs = new ArrayList<>();
        dagObjs.add("$null");
        int dictClassIdx = 9;
        int arrClassIdx = 10;
        int leafIdx = 11;
        dagObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(dictClassIdx)));
        dagObjs.add("bomb");
        for (int level = 0; level < 6; level++) {
            int childIdx = (level == 5) ? leafIdx : (4 + level);
            List<Object> refs = new ArrayList<>(16);
            for (int i = 0; i < 16; i++) {
                refs.add(new AppleBinaryPropertyList.Uid(childIdx));
            }
            dagObjs.add(Map.of(
                    "NS.objects", refs,
                    "$class", new AppleBinaryPropertyList.Uid(arrClassIdx)));
        }
        dagObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        dagObjs.add(classDescriptor("NSArray", List.of("NSArray", "NSObject")));
        dagObjs.add("leaf");
        byte[] dagArchive = wrapKeyedArchive(dagObjs, 1);
        long startNanos = System.nanoTime();
        IllegalArgumentException dagErr = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(dagArchive));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        assertTrue(dagErr.getMessage().contains("node budget"));
        assertTrue("DAG bomb should fail instantaneously, took " + elapsedMs + "ms", elapsedMs < 1000L);

        // 6a. Aliased raw byte[] amplification bomb (20 refs to one 64 KiB byte[] = 1.25 MiB > 768 KiB)
        List<Object> rawBlobObjs = new ArrayList<>();
        rawBlobObjs.add("$null");
        rawBlobObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(5)));
        rawBlobObjs.add("blobs");
        List<Object> blobRefs = new ArrayList<>(20);
        for (int i = 0; i < 20; i++) {
            blobRefs.add(new AppleBinaryPropertyList.Uid(4));
        }
        rawBlobObjs.add(Map.of(
                "NS.objects", blobRefs,
                "$class", new AppleBinaryPropertyList.Uid(6)));
        rawBlobObjs.add(new byte[64 * 1024]);
        rawBlobObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        rawBlobObjs.add(classDescriptor("NSArray", List.of("NSArray", "NSObject")));
        byte[] rawBlobArchive = wrapKeyedArchive(rawBlobObjs, 1);
        IllegalArgumentException rawBlobErr = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(rawBlobArchive));
        assertTrue(rawBlobErr.getMessage().contains("byte budget"));

        // 6b. Aliased NSData wrapper amplification bomb (20 refs to one 64 KiB NSData wrapper)
        List<Object> wrappedBlobObjs = new ArrayList<>();
        wrappedBlobObjs.add("$null");
        wrappedBlobObjs.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(6)));
        wrappedBlobObjs.add("blobs");
        List<Object> wrappedRefs = new ArrayList<>(20);
        for (int i = 0; i < 20; i++) {
            wrappedRefs.add(new AppleBinaryPropertyList.Uid(4));
        }
        wrappedBlobObjs.add(Map.of(
                "NS.objects", wrappedRefs,
                "$class", new AppleBinaryPropertyList.Uid(7)));
        wrappedBlobObjs.add(Map.of(
                "NS.data", new AppleBinaryPropertyList.Uid(5),
                "$class", new AppleBinaryPropertyList.Uid(8)));
        wrappedBlobObjs.add(new byte[64 * 1024]);
        wrappedBlobObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        wrappedBlobObjs.add(classDescriptor("NSArray", List.of("NSArray", "NSObject")));
        wrappedBlobObjs.add(classDescriptor("NSMutableData", List.of("NSMutableData", "NSData", "NSObject")));
        byte[] wrappedBlobArchive = wrapKeyedArchive(wrappedBlobObjs, 1);
        IllegalArgumentException wrappedBlobErr = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrappedBlobArchive));
        assertTrue(wrappedBlobErr.getMessage().contains("byte budget"));
    }

    @Test
    public void rejectsUidZeroInNonNullableSlotsWhileAllowingNullPropertyValues() {
        // 1. UID(0) as header key in NSURLRequest
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeRequest(buildRequestWithCustomHeaderRefs(
                        new AppleBinaryPropertyList.Uid(0), null, false)));

        // 2. UID(0) as header value in NSURLRequest
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeRequest(buildRequestWithCustomHeaderRefs(
                        null, new AppleBinaryPropertyList.Uid(0), false)));

        // 3. UID(0) as NS.relative in NSURL
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeRequest(buildRequestWithCustomHeaderRefs(
                        null, null, true)));

        // 4. UID(0) as NSDomain in NSError
        List<Object> nullDomainErr = new ArrayList<>();
        nullDomainErr.add("$null");
        nullDomainErr.add(Map.of(
                "NSCode", -999L,
                "NSDomain", new AppleBinaryPropertyList.Uid(0),
                "NSUserInfo", new AppleBinaryPropertyList.Uid(0),
                "$class", new AppleBinaryPropertyList.Uid(2)));
        nullDomainErr.add(classDescriptor("NSError", List.of("NSError", "NSObject")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeError(wrapKeyedArchive(nullDomainErr, 1)));

        // 5. UID(0) as NS.string inside NSString wrapper
        List<Object> nullWrappedStr = new ArrayList<>();
        nullWrappedStr.add("$null");
        nullWrappedStr.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)),
                "$class", new AppleBinaryPropertyList.Uid(4)));
        nullWrappedStr.add("wrapped");
        nullWrappedStr.add(Map.of(
                "NS.string", new AppleBinaryPropertyList.Uid(0),
                "$class", new AppleBinaryPropertyList.Uid(5)));
        nullWrappedStr.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        nullWrappedStr.add(classDescriptor("NSMutableString", List.of("NSMutableString", "NSString", "NSObject")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(nullWrappedStr, 1)));

        // 6. UID(0) as property key in additionalProperties
        List<Object> nullPropKey = new ArrayList<>();
        nullPropKey.add("$null");
        nullPropKey.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(0)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(2)),
                "$class", new AppleBinaryPropertyList.Uid(3)));
        nullPropKey.add("val");
        nullPropKey.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(nullPropKey, 1)));

        // 7. UID(0) as property value in additionalProperties still maps cleanly to null
        List<Object> nullPropVal = new ArrayList<>();
        nullPropVal.add("$null");
        nullPropVal.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(2), new AppleBinaryPropertyList.Uid(3)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(0), new AppleBinaryPropertyList.Uid(4)),
                "$class", new AppleBinaryPropertyList.Uid(5)));
        nullPropVal.add("nullable");
        nullPropVal.add("present");
        nullPropVal.add("ok");
        nullPropVal.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        Map<String, Object> decodedProps =
                NsurlSessionArchiveCodec.decodeAdditionalProperties(wrapKeyedArchive(nullPropVal, 1));
        assertEquals(2, decodedProps.size());
        assertTrue(decodedProps.containsKey("nullable"));
        assertNull(decodedProps.get("nullable"));
        assertEquals("ok", decodedProps.get("present"));
    }

    @Test
    public void appleBinaryPropertyListUsesPowerOfTwoWidthsAndFourByteOffsetsAbove64KiB() {
        assertEquals(1, AppleBinaryPropertyList.bytesRequired(0L));
        assertEquals(1, AppleBinaryPropertyList.bytesRequired(255L));
        assertEquals(2, AppleBinaryPropertyList.bytesRequired(256L));
        assertEquals(2, AppleBinaryPropertyList.bytesRequired(65535L));
        assertEquals(4, AppleBinaryPropertyList.bytesRequired(65536L));
        assertEquals(4, AppleBinaryPropertyList.bytesRequired(0xFFFF_FFFFL));
        assertEquals(8, AppleBinaryPropertyList.bytesRequired(0x1_0000_0000L));
        assertEquals(8, AppleBinaryPropertyList.bytesRequired(-1L));

        byte[] largeBody = new byte[70 * 1024];
        for (int i = 0; i < largeBody.length; i++) {
            largeBody[i] = (byte) (i & 0xff);
        }
        NsurlSessionArchiveCodec.ArchivedRequest largeReq = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/upload-64k"),
                "POST",
                Map.of("Content-Type", "application/octet-stream"),
                largeBody,
                60.0,
                0);
        byte[] encoded = NsurlSessionArchiveCodec.encodeRequest(largeReq);
        int trailerOffset = encoded.length - 32;
        int offsetSize = encoded[trailerOffset + 6] & 0xff;
        long offsetTableStart = ByteBuffer.wrap(encoded, trailerOffset + 24, 8).getLong();
        assertTrue("Expected offsetTableStart >= 65536, got " + offsetTableStart, offsetTableStart >= 65536L);
        assertEquals(4, offsetSize);
        assertEquals(largeReq, NsurlSessionArchiveCodec.decodeRequest(encoded));
    }

    @Test
    public void validatesNsNullHierarchyAndBoundsHttpResponseVersionAndToString() {
        // Malformed NSNull missing $classes at root of additionalProperties must be rejected
        List<Object> badNsNullMissingClasses = new ArrayList<>();
        badNsNullMissingClasses.add("$null");
        badNsNullMissingClasses.add(Map.of("$class", new AppleBinaryPropertyList.Uid(2)));
        badNsNullMissingClasses.add(Map.of("$classname", "NSNull"));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(
                        wrapKeyedArchive(badNsNullMissingClasses, 1)));

        // Malformed NSNull with invalid $classes hierarchy must be rejected
        List<Object> badNsNullWrongHierarchy = new ArrayList<>();
        badNsNullWrongHierarchy.add("$null");
        badNsNullWrongHierarchy.add(Map.of("$class", new AppleBinaryPropertyList.Uid(2)));
        badNsNullWrongHierarchy.add(classDescriptor("NSNull", List.of("EvilClass", "NSObject")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeAdditionalProperties(
                        wrapKeyedArchive(badNsNullWrongHierarchy, 1)));

        // ArchivedHttpResponse rejects unbounded / arbitrary caller-supplied httpVersion
        assertThrows(
                IllegalArgumentException.class,
                () -> new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                        URI.create("https://example.invalid/a"),
                        200,
                        "Bearer SECRET_TOKEN_12345",
                        Map.of(),
                        null,
                        -1L,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                        URI.create("https://example.invalid/a"),
                        200,
                        "HTTP/1.1-" + "x".repeat(256),
                        Map.of(),
                        null,
                        -1L,
                        null));

        // Valid HTTP versions accepted and toString() stays bounded and PII-free
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://example.invalid/secret?token=SECRET999"),
                200,
                "HTTP/2",
                Map.of("Set-Cookie", "session=COOKIE_SECRET"),
                "application/json",
                12L,
                "utf-8");
        assertEquals("HTTP/2", resp.httpVersion());
        String respStr = resp.toString();
        assertTrue(respStr.contains("httpVersion=HTTP/2"));
        assertFalse(respStr.contains("SECRET999"));
        assertFalse(respStr.contains("COOKIE_SECRET"));
        assertFalse(respStr.contains("example.invalid"));
    }

    @Test
    public void decodesWatchOs5SessionConfigSubclassesDefensiveFieldsAndBackgroundFlags() {
        // 1. Accept watchOS 5.3 / iOS 12 private NSURLSessionConfiguration subclasses and arbitrary
        //    subclasses whose $classes inheritance list contains NSURLSessionConfiguration + NSObject.
        for (String subClass : List.of(
                "__NSCFBackgroundSessionConfiguration",
                "__NSCFLocalSessionConfiguration",
                "__NSCFURLSessionConfiguration_Immutable",
                "__NSCFURLSessionConfiguration_Mutable",
                "__NSCFCustomWatch5SessionConfiguration")) {
            List<Object> objs = new ArrayList<>();
            objs.add("$null");
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("$class", new AppleBinaryPropertyList.Uid(2));
            root.put("_ignoreDidReceiveResponseDisposition", Boolean.TRUE);
            root.put("_IDSMessageTimeout", 90L);
            objs.add(root);
            objs.add(classDescriptor(subClass, List.of(subClass, "NSURLSessionConfiguration", "NSObject")));

            NsurlSessionArchiveCodec.ArchivedSessionConfiguration cfg =
                    NsurlSessionArchiveCodec.decodeSessionConfiguration(wrapKeyedArchive(objs, 1));
            assertEquals(subClass, cfg.archivedClassName());
            assertTrue(cfg.ignoreDidReceiveResponseDisposition());
            assertEquals(90L, cfg.idsMessageTimeout());
            assertFalse(cfg.requiresBackgroundSession());
        }

        // 2. Defensive clamping/fallbacks on weird timeouts & bad individual headers must NEVER
        //    throw and wipe _ignoreDidReceiveResponseDisposition or _IDSMessageTimeout.
        List<Object> defObjs = new ArrayList<>();
        defObjs.add("$null");
        LinkedHashMap<String, Object> defRoot = new LinkedHashMap<>();
        defObjs.add(defRoot); // idx 1
        defObjs.add("com.apple.mobileassetd.watch5"); // idx 2
        // HTTPAdditionalHeaders with: valid header, duplicate case-insensitive header, bad CRLF header,
        // non-string value (NSNull/object), and another valid header.
        defObjs.add("User-Agent"); // idx 3
        defObjs.add("MobileAsset/1.0"); // idx 4
        defObjs.add("user-agent"); // idx 5 (duplicate case-insensitive -> skipped)
        defObjs.add("Duplicate/2.0"); // idx 6
        defObjs.add("X-Bad-Crlf"); // idx 7
        defObjs.add("bad\r\nInject: 1"); // idx 8 (CRLF -> skipped)
        defObjs.add("X-Bad-Obj"); // idx 9
        defObjs.add(Map.of("$class", new AppleBinaryPropertyList.Uid(14))); // idx 10 (NSNull -> skipped)
        defObjs.add("X-Good-After-Bad"); // idx 11
        defObjs.add("kept"); // idx 12
        defObjs.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject"))); // idx 13
        defObjs.add(classDescriptor("NSNull", List.of("NSNull", "NSObject"))); // idx 14
        LinkedHashMap<String, Object> headerDict = new LinkedHashMap<>();
        headerDict.put("NS.keys", List.of(
                new AppleBinaryPropertyList.Uid(3),
                new AppleBinaryPropertyList.Uid(5),
                new AppleBinaryPropertyList.Uid(7),
                new AppleBinaryPropertyList.Uid(9),
                new AppleBinaryPropertyList.Uid(11)));
        headerDict.put("NS.objects", List.of(
                new AppleBinaryPropertyList.Uid(4),
                new AppleBinaryPropertyList.Uid(6),
                new AppleBinaryPropertyList.Uid(8),
                new AppleBinaryPropertyList.Uid(10),
                new AppleBinaryPropertyList.Uid(12)));
        headerDict.put("$class", new AppleBinaryPropertyList.Uid(13));
        defObjs.add(headerDict); // idx 15
        defObjs.add(classDescriptor(
                "__NSCFBackgroundSessionConfiguration",
                List.of("__NSCFBackgroundSessionConfiguration", "NSURLSessionConfiguration", "NSObject"))); // idx 16

        defRoot.put("identifier", new AppleBinaryPropertyList.Uid(2));
        defRoot.put("timeoutIntervalForRequest", 0.0); // zero -> fallback to 60.0
        defRoot.put("timeoutIntervalForResource", Double.MAX_VALUE); // > MAX -> clamped to 365d
        defRoot.put("_ignoreDidReceiveResponseDisposition", Boolean.TRUE);
        defRoot.put("_IDSMessageTimeout", 75L);
        defRoot.put("HTTPAdditionalHeaders", new AppleBinaryPropertyList.Uid(15));
        defRoot.put("$class", new AppleBinaryPropertyList.Uid(16));

        NsurlSessionArchiveCodec.ArchivedSessionConfiguration defensiveCfg =
                NsurlSessionArchiveCodec.decodeSessionConfiguration(wrapKeyedArchive(defObjs, 1));
        assertEquals("com.apple.mobileassetd.watch5", defensiveCfg.identifier());
        assertEquals("__NSCFBackgroundSessionConfiguration", defensiveCfg.archivedClassName());
        assertTrue(defensiveCfg.ignoreDidReceiveResponseDisposition());
        assertEquals(75L, defensiveCfg.idsMessageTimeout());
        assertEquals(NsurlSessionArchiveCodec.DEFAULT_TIMEOUT_FOR_REQUEST,
                defensiveCfg.timeoutIntervalForRequest(), 0.0);
        assertEquals(365.0 * 86400.0, defensiveCfg.timeoutIntervalForResource(), 0.0);
        assertEquals(Map.of("User-Agent", "MobileAsset/1.0", "X-Good-After-Bad", "kept"),
                defensiveCfg.httpAdditionalHeaders());

        // Also test timeoutIntervalForResource == 0.0 and negative timeoutIntervalForRequest fall back to defaults
        defRoot.put("timeoutIntervalForResource", 0.0);
        defRoot.put("timeoutIntervalForRequest", -5.0);
        NsurlSessionArchiveCodec.ArchivedSessionConfiguration zeroResCfg =
                NsurlSessionArchiveCodec.decodeSessionConfiguration(wrapKeyedArchive(defObjs, 1));
        assertEquals(NsurlSessionArchiveCodec.DEFAULT_TIMEOUT_FOR_RESOURCE,
                zeroResCfg.timeoutIntervalForResource(), 0.0);
        assertEquals(NsurlSessionArchiveCodec.DEFAULT_TIMEOUT_FOR_REQUEST,
                zeroResCfg.timeoutIntervalForRequest(), 0.0);
        assertTrue(zeroResCfg.ignoreDidReceiveResponseDisposition());

        // 3. Verify all 4 Apple _nsurlsessionproxy_requiresBackgroundSession flags (+ non-underscored fallbacks).
        for (String flagKey : List.of(
                "discretionary",
                "_allowsRetryForBackgroundDataTasks",
                "allowsRetryForBackgroundDataTasks",
                "_prefersInfraWiFi",
                "prefersInfraWiFi",
                "_shouldPreserveBackgroundSessionDisposition",
                "shouldPreserveBackgroundSessionDisposition")) {
            List<Object> flagObjs = new ArrayList<>();
            flagObjs.add("$null");
            LinkedHashMap<String, Object> flagRoot = new LinkedHashMap<>();
            flagRoot.put(flagKey, Boolean.TRUE);
            flagRoot.put("$class", new AppleBinaryPropertyList.Uid(2));
            flagObjs.add(flagRoot);
            flagObjs.add(classDescriptor("NSURLSessionConfiguration", List.of("NSURLSessionConfiguration", "NSObject")));

            NsurlSessionArchiveCodec.ArchivedSessionConfiguration flagCfg =
                    NsurlSessionArchiveCodec.decodeSessionConfiguration(wrapKeyedArchive(flagObjs, 1));
            assertTrue("Flag " + flagKey + " must enable requiresBackgroundSession()",
                    flagCfg.requiresBackgroundSession());
        }

        // 4. Cyclic UID inside HTTPAdditionalHeaders must still fail closed (never swallowed).
        List<Object> strCycleCfg = new ArrayList<>();
        strCycleCfg.add("$null");
        strCycleCfg.add(Map.of(
                "HTTPAdditionalHeaders", new AppleBinaryPropertyList.Uid(2),
                "$class", new AppleBinaryPropertyList.Uid(5)));
        strCycleCfg.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(3)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(4)),
                "$class", new AppleBinaryPropertyList.Uid(6)));
        strCycleCfg.add("X-Loop");
        strCycleCfg.add(Map.of(
                "NS.string", new AppleBinaryPropertyList.Uid(4),
                "$class", new AppleBinaryPropertyList.Uid(7)));
        strCycleCfg.add(classDescriptor("NSURLSessionConfiguration", List.of("NSURLSessionConfiguration", "NSObject")));
        strCycleCfg.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        strCycleCfg.add(classDescriptor("NSMutableString", List.of("NSMutableString", "NSString", "NSObject")));
        IllegalArgumentException cycleEx = assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeSessionConfiguration(wrapKeyedArchive(strCycleCfg, 1)));
        assertTrue(cycleEx.getMessage().contains("cycle"));

        // 5. Mismatched $classname != $classes[0] must be rejected even when $classes includes NSURLSessionConfiguration.
        List<Object> mismatchCfg1 = new ArrayList<>();
        mismatchCfg1.add("$null");
        mismatchCfg1.add(Map.of("$class", new AppleBinaryPropertyList.Uid(2)));
        mismatchCfg1.add(classDescriptor("SpoofedConfig", List.of("NSURLSessionConfiguration", "NSObject")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeSessionConfiguration(wrapKeyedArchive(mismatchCfg1, 1)));

        List<Object> mismatchCfg2 = new ArrayList<>();
        mismatchCfg2.add("$null");
        mismatchCfg2.add(Map.of("$class", new AppleBinaryPropertyList.Uid(2)));
        mismatchCfg2.add(classDescriptor(
                "NSURLSessionConfiguration",
                List.of("OtherSubclass", "NSURLSessionConfiguration", "NSObject")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionArchiveCodec.decodeSessionConfiguration(wrapKeyedArchive(mismatchCfg2, 1)));
    }

    private static byte[] buildRequestWithCustomHeaderRefs(
            AppleBinaryPropertyList.Uid overrideHeaderKey,
            AppleBinaryPropertyList.Uid overrideHeaderVal,
            boolean nullUrlRelative) {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        LinkedHashMap<String, Object> req = new LinkedHashMap<>();
        objects.add(req);

        int nsurlClassIdx = objects.size();
        objects.add(classDescriptor("NSURL", List.of("NSURL", "NSObject")));
        int relIdx = objects.size();
        objects.add("https://example.invalid/test");
        int urlIdx = objects.size();
        objects.add(Map.of(
                "NS.base", new AppleBinaryPropertyList.Uid(0),
                "NS.relative", new AppleBinaryPropertyList.Uid(nullUrlRelative ? 0 : relIdx),
                "$class", new AppleBinaryPropertyList.Uid(nsurlClassIdx)));
        int timeoutIdx = objects.size();
        objects.add(Double.valueOf(60.0));
        int cacheIdx = objects.size();
        objects.add(Long.valueOf(0L));
        int methodIdx = objects.size();
        objects.add("GET");
        int headerKeyIdx = objects.size();
        objects.add("X-Test");
        int headerValIdx = objects.size();
        objects.add("ok");
        int dictClassIdx = objects.size();
        objects.add(classDescriptor("NSDictionary", List.of("NSDictionary", "NSObject")));
        int headersIdx = objects.size();
        objects.add(Map.of(
                "NS.keys", List.of(overrideHeaderKey != null
                        ? overrideHeaderKey
                        : new AppleBinaryPropertyList.Uid(headerKeyIdx)),
                "NS.objects", List.of(overrideHeaderVal != null
                        ? overrideHeaderVal
                        : new AppleBinaryPropertyList.Uid(headerValIdx)),
                "$class", new AppleBinaryPropertyList.Uid(dictClassIdx)));
        int reqClassIdx = objects.size();
        objects.add(classDescriptor("NSURLRequest", List.of("NSURLRequest", "NSObject")));

        req.put("$0", 2L);
        req.put("$1", 9L);
        req.put("$2", 22L);
        req.put("__nsurlrequest_proto_prop_obj_1", new AppleBinaryPropertyList.Uid(urlIdx));
        req.put("__nsurlrequest_proto_prop_obj_2", new AppleBinaryPropertyList.Uid(timeoutIdx));
        req.put("__nsurlrequest_proto_prop_obj_3", new AppleBinaryPropertyList.Uid(cacheIdx));
        req.put("__nsurlrequest_proto_prop_obj_18", new AppleBinaryPropertyList.Uid(methodIdx));
        req.put("__nsurlrequest_proto_prop_obj_19", new AppleBinaryPropertyList.Uid(headersIdx));
        req.put("__nsurlrequest_proto_prop_obj_20", new AppleBinaryPropertyList.Uid(0));
        req.put("$class", new AppleBinaryPropertyList.Uid(reqClassIdx));
        return wrapKeyedArchive(objects, 1);
    }

    private static byte[] decodeBase64(String text) {
        return Base64.getMimeDecoder().decode(text);
    }

    private static Map<String, Object> classDescriptor(String name, List<String> classes) {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put("$classname", name);
        map.put("$classes", classes);
        return map;
    }

    private static byte[] wrapKeyedArchive(List<Object> objects, int rootIndex) {
        LinkedHashMap<String, Object> top = new LinkedHashMap<>();
        top.put("root", new AppleBinaryPropertyList.Uid(rootIndex));
        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        root.put("$version", 100000L);
        root.put("$archiver", "NSKeyedArchiver");
        root.put("$top", top);
        root.put("$objects", objects);
        return AppleBinaryPropertyList.encode(root);
    }

    private static byte[] buildSyntheticLegacyRequestArchive(
            long archiveVersion,
            long objectCount,
            int methodIndex,
            int headersIndex,
            int bodyIndex,
            String baseUrl,
            String relativeUrl,
            String method,
            byte[] body,
            boolean wrapStringsAndData) {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        LinkedHashMap<String, Object> req = new LinkedHashMap<>();
        objects.add(req);

        int nsurlClassIdx = objects.size();
        objects.add(classDescriptor("NSURL", List.of("NSURL", "NSObject")));

        int baseUidVal = 0;
        if (baseUrl != null) {
            int baseStrIdx = objects.size();
            objects.add(baseUrl);
            baseUidVal = objects.size();
            objects.add(Map.of(
                    "NS.base", new AppleBinaryPropertyList.Uid(0),
                    "NS.relative", new AppleBinaryPropertyList.Uid(baseStrIdx),
                    "$class", new AppleBinaryPropertyList.Uid(nsurlClassIdx)));
        }
        int relStrIdx = objects.size();
        objects.add(relativeUrl);
        int urlIdx = objects.size();
        objects.add(Map.of(
                "NS.base", new AppleBinaryPropertyList.Uid(baseUidVal),
                "NS.relative", new AppleBinaryPropertyList.Uid(relStrIdx),
                "$class", new AppleBinaryPropertyList.Uid(nsurlClassIdx)));

        int timeoutIdx = objects.size();
        objects.add(Double.valueOf(60.0));
        int cacheIdx = objects.size();
        objects.add(Long.valueOf(1L));

        int mutStrClassIdx = objects.size();
        objects.add(classDescriptor("NSMutableString", List.of("NSMutableString", "NSString", "NSObject")));
        int mutDataClassIdx = objects.size();
        objects.add(classDescriptor("NSMutableData", List.of("NSMutableData", "NSData", "NSObject")));
        int mutDictClassIdx = objects.size();
        objects.add(classDescriptor("NSMutableDictionary", List.of("NSMutableDictionary", "NSDictionary", "NSObject")));
        int reqClassIdx = objects.size();
        objects.add(classDescriptor("NSMutableURLRequest", List.of("NSMutableURLRequest", "NSURLRequest", "NSObject")));

        int methodIdx;
        if (wrapStringsAndData) {
            methodIdx = objects.size();
            objects.add(Map.of("NS.string", method, "$class", new AppleBinaryPropertyList.Uid(mutStrClassIdx)));
        } else {
            methodIdx = objects.size();
            objects.add(method);
        }

        int kUa = objects.size();
        objects.add("User-Agent");
        int kShadow = objects.size();
        objects.add("__hhaa__");
        int vUa;
        if (wrapStringsAndData) {
            vUa = objects.size();
            objects.add(Map.of("NS.string", "watchOS/5.3", "$class", new AppleBinaryPropertyList.Uid(mutStrClassIdx)));
        } else {
            vUa = objects.size();
            objects.add("watchOS/5.3");
        }
        int vShadow = objects.size();
        objects.add("\r\n\r\nYnBsaXN0MDDQ");

        int headersIdx = objects.size();
        objects.add(Map.of(
                "NS.keys", List.of(new AppleBinaryPropertyList.Uid(kUa), new AppleBinaryPropertyList.Uid(kShadow)),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(vUa), new AppleBinaryPropertyList.Uid(vShadow)),
                "$class", new AppleBinaryPropertyList.Uid(mutDictClassIdx)));

        int bodyIdx = 0;
        if (body != null) {
            if (wrapStringsAndData) {
                bodyIdx = objects.size();
                objects.add(Map.of("NS.data", body, "$class", new AppleBinaryPropertyList.Uid(mutDataClassIdx)));
            } else {
                bodyIdx = objects.size();
                objects.add(body);
            }
        }

        req.put("$0", 2L);
        req.put("$1", archiveVersion);
        req.put("$2", objectCount);
        req.put("__nsurlrequest_proto_prop_obj_1", new AppleBinaryPropertyList.Uid(urlIdx));
        req.put("__nsurlrequest_proto_prop_obj_2", new AppleBinaryPropertyList.Uid(timeoutIdx));
        req.put("__nsurlrequest_proto_prop_obj_3", new AppleBinaryPropertyList.Uid(cacheIdx));
        req.put("__nsurlrequest_proto_prop_obj_" + methodIndex, new AppleBinaryPropertyList.Uid(methodIdx));
        req.put("__nsurlrequest_proto_prop_obj_" + headersIndex, new AppleBinaryPropertyList.Uid(headersIdx));
        req.put("__nsurlrequest_proto_prop_obj_" + bodyIndex, new AppleBinaryPropertyList.Uid(bodyIdx));
        req.put("$class", new AppleBinaryPropertyList.Uid(reqClassIdx));
        return wrapKeyedArchive(objects, 1);
    }
}
