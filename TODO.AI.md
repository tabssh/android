# AI TODO

- Reproduce the reported freeze in Settings > General and capture an Android ANR trace that covers opening the page through the stall. The supplied debug log ends at MainActivity startup and contains no Settings navigation or ANR stack. Inspect the trace, identify and fix the main-thread blocker, add a regression check, and remove this item. The Sync Settings SAF location-name lookup already runs on Dispatchers.IO and is covered by SyncSettingsReadinessUiTest.syncLocationProviderLookupRunsOffMainThread().
