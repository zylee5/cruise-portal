-- F-10.4: each passed menu file records its malware scan result (D-01-D-02 contract, Decision 9).
-- CLEAN: ClamAV scanned the file. SKIPPED: the cloud profile disabled the scan.
-- Files that passed before this migration keep a null result.
ALTER TABLE dining_menu_file ADD COLUMN scan_result text
  CONSTRAINT dining_menu_file_scan_result CHECK (scan_result IS NULL OR (scan_result IN ('CLEAN','SKIPPED') AND status='PASSED'));
