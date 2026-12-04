window.BENCHMARK_DATA = {
  "lastUpdate": 1796375629345,
  "repoUrl": "https://github.com/Countly/countly-sdk-android",
  "entries": {
    "Countly Android SDK": [
      {
        "commit": {
          "author": {
            "email": "57103426+arifBurakDemiray@users.noreply.github.com",
            "name": "Arif Burak Demiray",
            "username": "arifBurakDemiray"
          },
          "committer": {
            "email": "noreply@github.com",
            "name": "GitHub",
            "username": "web-flow"
          },
          "distinct": true,
          "id": "54ad8e5e3893aeb1c1c587a7235c4dc1d910ed80",
          "message": "Merge pull request #679 from Countly/perf-ci\n\nci: check size, call cost and leaks on pull requests",
          "timestamp": "2026-12-04T12:03:22+03:00",
          "tree_id": "87d5a12cd1606234b1f2889080050917c16f7d5a",
          "url": "https://github.com/Countly/countly-sdk-android/commit/54ad8e5e3893aeb1c1c587a7235c4dc1d910ed80"
        },
        "date": 1796375629058,
        "tool": "customSmallerIsBetter",
        "benches": [
          {
            "name": "sdk.aar_bytes",
            "value": 497293,
            "unit": "bytes"
          },
          {
            "name": "sdk.dex_bytes",
            "value": 540216,
            "unit": "bytes"
          },
          {
            "name": "sdk.classes",
            "value": 276,
            "unit": ""
          },
          {
            "name": "sdk.method_refs",
            "value": 2874,
            "unit": ""
          },
          {
            "name": "native.aar_bytes",
            "value": 1816895,
            "unit": "bytes"
          },
          {
            "name": "native.arm64-v8a.so_bytes",
            "value": 1350248,
            "unit": "bytes"
          },
          {
            "name": "native.armeabi.so_bytes",
            "value": 128456,
            "unit": "bytes"
          },
          {
            "name": "native.armeabi-v7a.so_bytes",
            "value": 940892,
            "unit": "bytes"
          },
          {
            "name": "native.x86.so_bytes",
            "value": 1243504,
            "unit": "bytes"
          },
          {
            "name": "native.x86_64.so_bytes",
            "value": 1332424,
            "unit": "bytes"
          },
          {
            "name": "native.dex_bytes",
            "value": 2144,
            "unit": "bytes"
          },
          {
            "name": "native.classes",
            "value": 1,
            "unit": ""
          },
          {
            "name": "native.method_refs",
            "value": 22,
            "unit": ""
          },
          {
            "name": "addRequestToFullQueue.allocations",
            "value": 1177.121951219512,
            "unit": ""
          },
          {
            "name": "addRequestToFullQueue.time",
            "value": 1850090.487804878,
            "unit": "ns"
          },
          {
            "name": "init.allocations",
            "value": 1213.8073394495414,
            "unit": ""
          },
          {
            "name": "init.time",
            "value": 540581.875862069,
            "unit": "ns"
          },
          {
            "name": "initWithFullQueue.allocations",
            "value": 23483.03448275862,
            "unit": ""
          },
          {
            "name": "initWithFullQueue.time",
            "value": 3583744.0517241377,
            "unit": "ns"
          },
          {
            "name": "queueDrain.allocations",
            "value": 791.99,
            "unit": ""
          },
          {
            "name": "queueDrain.time",
            "value": 466173.4675,
            "unit": "ns"
          },
          {
            "name": "recordEvent.allocations",
            "value": 8299.530303030304,
            "unit": ""
          },
          {
            "name": "recordEvent.time",
            "value": 1183282.1264367816,
            "unit": "ns"
          },
          {
            "name": "startAndStopView.allocations",
            "value": 12715.882352941177,
            "unit": ""
          },
          {
            "name": "startAndStopView.time",
            "value": 1823546.875,
            "unit": "ns"
          },
          {
            "name": "timerTick.allocations",
            "value": 562.0556792873051,
            "unit": ""
          },
          {
            "name": "timerTick.time",
            "value": 378047.6951219512,
            "unit": "ns"
          },
          {
            "name": "userProfileSave.allocations",
            "value": 289.1054852320675,
            "unit": ""
          },
          {
            "name": "userProfileSave.time",
            "value": 221904.33544303797,
            "unit": "ns"
          }
        ]
      }
    ]
  }
}