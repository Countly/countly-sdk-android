window.BENCHMARK_DATA = {
  "lastUpdate": 1796380555562,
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
      },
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
          "id": "e98485a2b7e18230c0352255b0e6668cbd16927a",
          "message": "Merge pull request #680 from Countly/perf-app-impact\n\nci(performance): app impact as most apps start the SDK",
          "timestamp": "2026-12-04T13:24:09+03:00",
          "tree_id": "6d50d9aaa40c5b5d2c2b545d633da24f747c94d3",
          "url": "https://github.com/Countly/countly-sdk-android/commit/e98485a2b7e18230c0352255b0e6668cbd16927a"
        },
        "date": 1796380434430,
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
            "value": 1176,
            "unit": ""
          },
          {
            "name": "addRequestToFullQueue.time",
            "value": 1795792.2923076923,
            "unit": "ns"
          },
          {
            "name": "init.allocations",
            "value": 1213.0444444444445,
            "unit": ""
          },
          {
            "name": "init.time",
            "value": 529623.0222222223,
            "unit": "ns"
          },
          {
            "name": "initWithFullQueue.allocations",
            "value": 23483,
            "unit": ""
          },
          {
            "name": "initWithFullQueue.time",
            "value": 3068366.671875,
            "unit": "ns"
          },
          {
            "name": "queueDrain.allocations",
            "value": 792.03,
            "unit": ""
          },
          {
            "name": "queueDrain.time",
            "value": 453201.805,
            "unit": "ns"
          },
          {
            "name": "recordEvent.allocations",
            "value": 8369.012195121952,
            "unit": ""
          },
          {
            "name": "recordEvent.time",
            "value": 1028320.5426829269,
            "unit": "ns"
          },
          {
            "name": "startAndStopView.allocations",
            "value": 13261.822580645161,
            "unit": ""
          },
          {
            "name": "startAndStopView.time",
            "value": 1529721.2016129033,
            "unit": "ns"
          },
          {
            "name": "timerTick.allocations",
            "value": 561.1794871794872,
            "unit": ""
          },
          {
            "name": "timerTick.time",
            "value": 311880.0585501859,
            "unit": "ns"
          },
          {
            "name": "userProfileSave.allocations",
            "value": 290.03977900552485,
            "unit": ""
          },
          {
            "name": "userProfileSave.time",
            "value": 200627.65193370165,
            "unit": "ns"
          }
        ]
      }
    ],
    "Countly Android SDK app impact (emulator)": [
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
        "date": 1796375753297,
        "tool": "customSmallerIsBetter",
        "benches": [
          {
            "name": "coldStart.memoryHeapSizeLast",
            "value": 3114,
            "unit": "KB"
          },
          {
            "name": "coldStart.memoryRssAnonLast",
            "value": 31632,
            "unit": "KB"
          },
          {
            "name": "coldStart.memoryRssFileLast",
            "value": 64056,
            "unit": "KB"
          },
          {
            "name": "coldStart.sdkInit",
            "value": 3.609966,
            "unit": "ms"
          },
          {
            "name": "coldStart.timeToInitialDisplay",
            "value": 363.044479,
            "unit": "ms"
          },
          {
            "name": "coldStartWithFullQueue.memoryHeapSizeLast",
            "value": 7847,
            "unit": "KB"
          },
          {
            "name": "coldStartWithFullQueue.memoryRssAnonLast",
            "value": 37056,
            "unit": "KB"
          },
          {
            "name": "coldStartWithFullQueue.memoryRssFileLast",
            "value": 64400,
            "unit": "KB"
          },
          {
            "name": "coldStartWithFullQueue.sdkInit",
            "value": 11.851356,
            "unit": "ms"
          },
          {
            "name": "coldStartWithFullQueue.timeToInitialDisplay",
            "value": 378.616298,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameDurationCpu.p50",
            "value": 8.1265285,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameDurationCpu.p90",
            "value": 11.889909800000002,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameOverrun.p50",
            "value": -7.234354,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameOverrun.p90",
            "value": -2.659304099999998,
            "unit": "ms"
          },
          {
            "name": "app.apk_bytes",
            "value": 135077,
            "unit": "bytes"
          }
        ]
      },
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
          "id": "e98485a2b7e18230c0352255b0e6668cbd16927a",
          "message": "Merge pull request #680 from Countly/perf-app-impact\n\nci(performance): app impact as most apps start the SDK",
          "timestamp": "2026-12-04T13:24:09+03:00",
          "tree_id": "6d50d9aaa40c5b5d2c2b545d633da24f747c94d3",
          "url": "https://github.com/Countly/countly-sdk-android/commit/e98485a2b7e18230c0352255b0e6668cbd16927a"
        },
        "date": 1796380555462,
        "tool": "customSmallerIsBetter",
        "benches": [
          {
            "name": "coldStart.memoryHeapSizeLast",
            "value": 3630,
            "unit": "KB"
          },
          {
            "name": "coldStart.memoryRssAnonLast",
            "value": 32272,
            "unit": "KB"
          },
          {
            "name": "coldStart.memoryRssFileLast",
            "value": 64272,
            "unit": "KB"
          },
          {
            "name": "coldStart.sdkInit",
            "value": 8.258966,
            "unit": "ms"
          },
          {
            "name": "coldStart.timeToInitialDisplay",
            "value": 353.17917,
            "unit": "ms"
          },
          {
            "name": "coldStartWithFullQueue.memoryHeapSizeLast",
            "value": 10366,
            "unit": "KB"
          },
          {
            "name": "coldStartWithFullQueue.memoryRssAnonLast",
            "value": 40416,
            "unit": "KB"
          },
          {
            "name": "coldStartWithFullQueue.memoryRssFileLast",
            "value": 64576,
            "unit": "KB"
          },
          {
            "name": "coldStartWithFullQueue.sdkInit",
            "value": 13.668827,
            "unit": "ms"
          },
          {
            "name": "coldStartWithFullQueue.timeToInitialDisplay",
            "value": 367.941845,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameDurationCpu.p50",
            "value": 6.2525635,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameDurationCpu.p90",
            "value": 10.920413400000005,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameOverrun.p50",
            "value": -8.918155500000001,
            "unit": "ms"
          },
          {
            "name": "screenSwitch.frameOverrun.p90",
            "value": -4.876369299999997,
            "unit": "ms"
          },
          {
            "name": "app.apk_bytes",
            "value": 137357,
            "unit": "bytes"
          }
        ]
      }
    ]
  }
}