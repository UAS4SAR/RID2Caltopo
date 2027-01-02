public enum CaltopoArtifactSyncPolicy {
    /// Once initialized, automatic polls remain incremental until an operator requests a full reload.
    public static func fullRefreshRequired(lastSuccessfulCursorMilliseconds: Int64, manualReload: Bool) -> Bool {
        if CoreFlags.caltopo, let rust = R2cNative.caltopoFullArtifactRefreshRequired(lastSync: lastSuccessfulCursorMilliseconds, manualReload: manualReload) {
            return rust
        }
        return lastSuccessfulCursorMilliseconds == 0 || manualReload
    }
}
