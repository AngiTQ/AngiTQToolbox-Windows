using System.Formats.Tar;
using System.IO.Compression;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Tools;
using SkiaSharp;
using Xunit;

namespace AngiTQToolbox.Core.Tests;

public class CoreEnginesTests
{
    [Fact]
    public void FileDetector_Identifies_Bidirectional_Office_And_Disguised_Archive()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            // 1. Real DOCX renamed to .zip -> detected as Office document!
            string fakeZipDocx = Path.Combine(tmp, "report.zip");
            using (var z = ZipFile.Open(fakeZipDocx, ZipArchiveMode.Create))
            {
                using (var sw = new StreamWriter(z.CreateEntry("[Content_Types].xml").Open())) sw.Write("<Types/>");
                using (var sw = new StreamWriter(z.CreateEntry("word/document.xml").Open())) sw.Write("<w:document/>");
            }
            var r1 = FileDetector.InspectFile(fakeZipDocx);
            Assert.True(r1.IsOfficeDocument);
            Assert.Equal("docx", r1.DetectedExt);
            Assert.True(r1.IsDisguised);

            // 2. Real ZIP renamed to .docx -> detected as disguised archive!
            string fakeDocxZip = Path.Combine(tmp, "secret.docx");
            using (var z = ZipFile.Open(fakeDocxZip, ZipArchiveMode.Create))
            {
                using (var sw = new StreamWriter(z.CreateEntry("hello.txt").Open())) sw.Write("hello world");
            }
            var r2 = FileDetector.InspectFile(fakeDocxZip);
            Assert.True(r2.IsArchive);
            Assert.False(r2.IsOfficeDocument);
            Assert.True(r2.IsDisguised);
        }
        finally
        {
            Directory.Delete(tmp, recursive: true);
        }
    }

    [Fact]
    public async Task Camouflage_CreateAndRestore_WorksLosslessly()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq-camo-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            string png = Path.Combine(tmp, "cover.png");
            using (var bmp = new SKBitmap(32, 32))
            {
                bmp.Erase(SKColors.CornflowerBlue);
                using var img = SKImage.FromBitmap(bmp);
                using var data = img.Encode(SKEncodedImageFormat.Png, 100);
                File.WriteAllBytes(png, data.ToArray());
            }

            string payload = Path.Combine(tmp, "note.txt");
            File.WriteAllText(payload, "AngiTQ NativeAOT Seed Test");

            string seedPng = Path.Combine(tmp, "seed.png");
            var res = await FileCamouflageEngine.CreateSeedAsync(png, [payload], seedPng, archiveFormat: "zip");
            Assert.True(res.Success, res.Message);

            var inspected = FileDetector.InspectFile(seedPng);
            Assert.True(inspected.IsDisguised);
            Assert.Equal("zip", inspected.EmbeddedArchiveFormat);
            Assert.True(inspected.EmbeddedArchiveOffset > 64);

            string restoreDir = Path.Combine(tmp, "out");
            var restore = await FileCamouflageEngine.RestoreSeedArchiveAsync(seedPng, restoreDir);
            Assert.True(restore.Success, restore.Message);
            Assert.Single(Directory.GetFiles(restoreDir, "*.zip"));
        }
        finally
        {
            Directory.Delete(tmp, recursive: true);
        }
    }

    [Fact]
    public async Task ImageConfusion_RoundTrip_IsBitExact()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq-img-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            string orig = Path.Combine(tmp, "orig.png");
            // 64x64 aligns with 32x32 block grid (BlockScramble pads non-multiples of 32 identically to Android)
            using (var bmp = new SKBitmap(64, 64))
            {
                for (int y = 0; y < 64; y++)
                    for (int x = 0; x < 64; x++)
                        bmp.SetPixel(x, y, new SKColor((byte)(x * 3), (byte)(y * 3), (byte)((x + y) % 255), 255));
                using var img = SKImage.FromBitmap(bmp);
                using var data = img.Encode(SKEncodedImageFormat.Png, 100);
                File.WriteAllBytes(orig, data.ToArray());
            }

            ConfusionAlgorithm[] allSixAndroidModes =
            [
                ConfusionAlgorithm.TomatoScramble,
                ConfusionAlgorithm.BlockScramble,
                ConfusionAlgorithm.PerPixelScramble,
                ConfusionAlgorithm.RowPixelScramble,
                ConfusionAlgorithm.PicEncryptRow,
                ConfusionAlgorithm.PicEncryptRowColumn
            ];

            foreach (var algo in allSixAndroidModes)
            {
                string key = ImageConfusionEngine.GetDefaultKey(algo);
                string enc = Path.Combine(tmp, $"{algo}_enc.png");
                string dec = Path.Combine(tmp, $"{algo}_dec.png");
                Assert.True(await ImageConfusionEngine.ProcessImageAsync(orig, enc, algo, decrypt: false, key));
                Assert.True(await ImageConfusionEngine.ProcessImageAsync(enc, dec, algo, decrypt: true, key));

                using var b1 = SKBitmap.Decode(orig);
                using var b2 = SKBitmap.Decode(dec);
                Assert.Equal(b1.Width, b2.Width);
                Assert.Equal(b1.Height, b2.Height);
                for (int y = 0; y < b1.Height; y++)
                    for (int x = 0; x < b1.Width; x++)
                        Assert.Equal(b1.GetPixel(x, y), b2.GetPixel(x, y));
            }
        }
        finally
        {
            Directory.Delete(tmp, recursive: true);
        }
    }

    [Fact]
    public void BatchRename_TwoPhase_HandlesCollisionsAndUndo()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq-ren-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            string f1 = Path.Combine(tmp, "a.txt");
            string f2 = Path.Combine(tmp, "b.txt");
            File.WriteAllText(f1, "1");
            File.WriteAllText(f2, "2");

            var plan = BatchRenameEngine.BuildPlan([f1, f2], new BatchRenameOptions(Prefix: "item_", AddNumbering: true, StartNumber: 1, PaddingDigits: 2));
            var undo = BatchRenameEngine.ExecutePlan(plan);
            Assert.True(File.Exists(Path.Combine(tmp, "item_a_01.txt")));
            Assert.True(File.Exists(Path.Combine(tmp, "item_b_02.txt")));

            BatchRenameEngine.ExecutePlan(undo);
            Assert.True(File.Exists(f1));
            Assert.True(File.Exists(f2));
        }
        finally
        {
            Directory.Delete(tmp, recursive: true);
        }
    }

    [Fact]
    public void SplitArchiveHelper_IdentifiesContinuationParts()
    {
        Assert.False(SplitArchiveHelper.IsContinuationVolume("movie.7z.001"));
        Assert.True(SplitArchiveHelper.IsContinuationVolume("movie.7z.002"));
        Assert.False(SplitArchiveHelper.IsContinuationVolume("pack.part1.rar"));
        Assert.True(SplitArchiveHelper.IsContinuationVolume("pack.part2.rar"));
        Assert.True(SplitArchiveHelper.IsContinuationVolume("data.z01"));
        Assert.True(SplitArchiveHelper.IsContinuationVolume("data.r00"));
    }

    [Fact]
    public void PasswordEncryption_RoundTrip_Works()
    {
        string enc = AppSettingsStore.EncryptPassword("AngiTQ@2026!");
        Assert.StartsWith("ENC:", enc);
        Assert.Equal("AngiTQ@2026!", AppSettingsStore.DecryptPassword(enc));
    }

    [Fact]
    public void SplitArchiveAdvancedEngine_ReconstructsCrossPrefixRar5_AndSuggestsCleanName()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq_rar5_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            // Minimal valid RAR5 signature + MAIN header (type=1, flags=0, arcFlags=0x03 [VOLUME|VOLNUM], volNum=v)
            static byte[] MakeRar5Vol(byte volNum) =>
                [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x01, 0x00, 0x03, volNum];

            string p2 = Path.Combine(tmp, "random_b_part.bin");
            string p1 = Path.Combine(tmp, "other_a_head.dat");
            File.WriteAllBytes(p2, MakeRar5Vol(1));
            File.WriteAllBytes(p1, MakeRar5Vol(0));

            var recon = SplitArchiveAdvancedEngine.Reconstruct(p2);
            Assert.True(recon.IsMultiVolume);
            Assert.True(recon.UsedCrossPrefixChain);
            Assert.Equal(2, recon.OrderedVolumes.Count);
            Assert.Equal(p1, recon.PrimaryFile);

            Assert.Equal("demo.7z.001", SplitArchiveAdvancedEngine.SuggestCleanSplitName("demo.7z.001.mp4"));
            Assert.Equal("movie.part1.rar", SplitArchiveAdvancedEngine.SuggestCleanSplitName("movie.part1.rar.txt"));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public async Task FileOperations_ConflictDetection_HexDump_AndSha256_Work()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq_ops_{Guid.NewGuid():N}");
        string srcDir = Path.Combine(tmp, "src");
        string dstDir = Path.Combine(tmp, "dst");
        Directory.CreateDirectory(srcDir);
        Directory.CreateDirectory(dstDir);
        try
        {
            string s1 = Path.Combine(srcDir, "hello.txt");
            string d1 = Path.Combine(dstDir, "hello.txt");
            File.WriteAllText(s1, "AngiTQ-v3");
            File.WriteAllText(d1, "OldContent");

            var check = FileOperationsEngine.DetectPasteConflicts([s1], dstDir);
            Assert.True(check.HasConflicts);
            Assert.Equal(1, check.TotalConflicts);

            FileOperationsEngine.ExecuteTransfer(s1, dstDir, isMove: false, ConflictStrategy.Rename);
            Assert.True(File.Exists(Path.Combine(dstDir, "hello - 副本.txt")));

            string sha = await FileOperationsEngine.ComputeSha256Async(s1);
            Assert.Equal(64, sha.Length);

            string hex = FileOperationsEngine.ReadHexDump(s1, 64);
            Assert.Contains("41 6E 67 69 54 51", hex);
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public void SplitArchiveHelper_GetArchiveBaseName_StripsCompoundTarAndSplits()
    {
        Assert.Equal("project", SplitArchiveHelper.GetArchiveBaseName("project.tar.gz"));
        Assert.Equal("project", SplitArchiveHelper.GetArchiveBaseName("project.tar.bz2"));
        Assert.Equal("project", SplitArchiveHelper.GetArchiveBaseName("project.tar.xz"));
        Assert.Equal("project", SplitArchiveHelper.GetArchiveBaseName("project.tgz"));
        Assert.Equal("project", SplitArchiveHelper.GetArchiveBaseName("project.tbz2"));
        Assert.Equal("project", SplitArchiveHelper.GetArchiveBaseName("project.txz"));
        Assert.Equal("backup", SplitArchiveHelper.GetArchiveBaseName("backup.tar.gz.001"));
        Assert.Equal("archive", SplitArchiveHelper.GetArchiveBaseName("archive.7z.001"));
        Assert.Equal("movie", SplitArchiveHelper.GetArchiveBaseName("movie.part1.rar"));
        Assert.Equal("report", SplitArchiveHelper.GetArchiveBaseName("report.txt.gz"));
        Assert.Equal("demo", SplitArchiveHelper.GetArchiveBaseName("demo.7z001删"));
    }

    [Fact]
    public void SplitArchiveNameUtils_NormalizesObfuscatedNames_AndProtectsNormalFiles()
    {
        Assert.Equal("123.7z.001", SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName("123.7z001删"));
        Assert.Equal("123.part1.rar", SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName("123.part1.r_a_r.mp4"));
        Assert.Equal("123.zip", SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName("123.zip_删.txt"));
        Assert.Equal("demo.7z.002", SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName("demo.7z.002.bak"));

        // Must NOT falsely corrupt normal media / checksum / library filenames
        Assert.Null(SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName("IMG.001.jpg"));
        Assert.Null(SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName("movie.2025.mp4"));
        Assert.Null(SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName("app.zip.sha256"));
    }

    [Fact]
    public void SplitArchiveBinaryInspector_DetectsFalseSplit_AndMagicMismatch()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq_splitfix_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            // 1. False split: valid standalone ZIP renamed to pack.zip.001
            string fakeSplit = Path.Combine(tmp, "pack.zip.001");
            using (var zip = ZipFile.Open(fakeSplit, ZipArchiveMode.Create))
            {
                var entry = zip.CreateEntry("hello.txt");
                using var sw = new StreamWriter(entry.Open());
                sw.Write("standalone zip masquerading as .001");
            }

            // 2. Disguised PNG renamed to .txt
            string fakeTxt = Path.Combine(tmp, "pic.txt");
            using (var bmp = new SKBitmap(8, 8))
            {
                bmp.Erase(SKColors.DeepSkyBlue);
                using var img = SKImage.FromBitmap(bmp);
                using var data = img.Encode(SKEncodedImageFormat.Png, 100);
                File.WriteAllBytes(fakeTxt, data.ToArray());
            }

            var plans = SplitArchiveBinaryInspector.PlanBatchCorrections([fakeSplit, fakeTxt]);
            var splitPlan = plans.First(p => p.FilePath == fakeSplit);
            Assert.True(splitPlan.NeedsFix);
            Assert.Equal(BinarySplitVerdict.StandaloneComplete, splitPlan.BinaryVerdict);
            Assert.Equal("pack.zip", splitPlan.SuggestedName);

            // Reconstruct must treat false split as standalone (IsMultiVolume == false)
            var recon = SplitArchiveAdvancedEngine.Reconstruct(fakeSplit);
            Assert.False(recon.IsMultiVolume);

            var pngPlan = plans.First(p => p.FilePath == fakeTxt);
            Assert.True(pngPlan.NeedsFix);
            Assert.Equal("pic.png", pngPlan.SuggestedName);

            // Execute two-phase batch renames
            var jobs = plans.Where(x => x.NeedsFix && x.SuggestedName != null).Select(x => (x.FilePath, x.SuggestedName!)).ToList();
            var results = SplitArchiveBinaryInspector.ExecutePlannedBatchRenames(jobs);
            Assert.Equal(2, results.Count);
            Assert.True(File.Exists(Path.Combine(tmp, "pack.zip")));
            Assert.True(File.Exists(Path.Combine(tmp, "pic.png")));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public async Task ArchiveEngine_CompoundTarGz_ExtractsWithoutDotTar_AndUnpacksNestedZip()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq_nested_{Guid.NewGuid():N}");
        string stage = Path.Combine(tmp, "stage");
        string outRoot = Path.Combine(tmp, "out");
        Directory.CreateDirectory(stage);
        Directory.CreateDirectory(outRoot);
        try
        {
            // Create inner.zip inside stage directory
            string innerZip = Path.Combine(stage, "inner.zip");
            using (var zip = ZipFile.Open(innerZip, ZipArchiveMode.Create))
            {
                var entry = zip.CreateEntry("secret.txt");
                using var sw = new StreamWriter(entry.Open());
                sw.Write("NESTED-OK");
            }
            File.WriteAllText(Path.Combine(stage, "readme.txt"), "OUTER-OK");

            // Pack stage into bundle.tar.gz
            string tarGzPath = Path.Combine(tmp, "bundle.tar.gz");
            using (var outFs = File.Create(tarGzPath))
            using (var gz = new GZipStream(outFs, CompressionLevel.Optimal))
            {
                TarFile.CreateFromDirectory(stage, gz, includeBaseDirectory: false);
            }

            // Extract with ExtractToSubfolder=true and NestedExtract=true
            var res = await ArchiveEngine.ExtractAsync(
                tarGzPath,
                outRoot,
                new ExtractOptions(ExtractToSubfolder: true, NestedExtract: true, MaxNestedDepth: 3));

            Assert.True(res.Success, res.Message);
            string expectedFolder = Path.Combine(outRoot, "bundle");
            Assert.Equal(expectedFolder, res.OutputPath);
            Assert.True(Directory.Exists(expectedFolder));
            Assert.False(Directory.Exists(Path.Combine(outRoot, "bundle.tar")));
            Assert.Empty(Directory.GetFiles(expectedFolder, "*.tar"));
            Assert.True(File.Exists(Path.Combine(expectedFolder, "readme.txt")));

            // Nested inner.zip must be unpacked into expectedFolder/inner/secret.txt and deleted!
            Assert.False(File.Exists(Path.Combine(expectedFolder, "inner.zip")));
            string nestedSecret = Path.Combine(expectedFolder, "inner", "secret.txt");
            Assert.True(File.Exists(nestedSecret));
            Assert.Equal("NESTED-OK", File.ReadAllText(nestedSecret));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public void ArchiveEngine_BuildEffectiveMethodHint_And_ResolveAllTenFormats()
    {
        // Verify ZIP encryption mode is always preserved with '|' separator even when Method is empty or Deflate
        Assert.Equal("|AES-256", ArchiveEngine.BuildEffectiveMethodHint("zip", new CompressOptions("zip", 5, "pass", ZipEncryptionMode: "AES-256")));
        Assert.Equal("|ZipCrypto", ArchiveEngine.BuildEffectiveMethodHint("zip", new CompressOptions("zip", 5, "pass", ZipEncryptionMode: "ZipCrypto")));
        Assert.Equal("Deflate|STANDARD", ArchiveEngine.BuildEffectiveMethodHint("zip", new CompressOptions("zip", 5, "pass", Method: "Deflate", ZipEncryptionMode: "STANDARD")));
        Assert.Equal("Deflate", ArchiveEngine.BuildEffectiveMethodHint("zip", new CompressOptions("zip", 5, "", Method: "Deflate")));
        Assert.Equal("LZMA2", ArchiveEngine.BuildEffectiveMethodHint("7z", new CompressOptions("7z", 5, "pass", Method: "LZMA2")));
        Assert.Equal(string.Empty, ArchiveEngine.BuildEffectiveMethodHint("tar", new CompressOptions("tar", 0, "pass", Method: "LZMA2")));
        Assert.Equal(string.Empty, ArchiveEngine.BuildEffectiveMethodHint("wim", new CompressOptions("wim", 5, "pass", Method: "LZMA2")));

        string tmp = Path.Combine(Path.GetTempPath(), $"angitq_fmt_resolve_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            string f1 = Path.Combine(tmp, "a.txt");
            string f2 = Path.Combine(tmp, "b.txt");
            string sub = Path.Combine(tmp, "folder");
            File.WriteAllText(f1, "hello");
            File.WriteAllText(f2, "world");
            Directory.CreateDirectory(sub);

            Assert.EndsWith("demo.zip", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "zip", [f1]));
            Assert.EndsWith("demo.7z", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "7z", [f1]));
            Assert.EndsWith("demo.tar", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "tar", [f1]));
            Assert.EndsWith("demo.tar.gz", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "tar.gz", [f1]));
            Assert.EndsWith("demo.tar.bz2", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "tar.bz2", [f1]));
            Assert.EndsWith("demo.tar.xz", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "tar.xz", [f1]));
            Assert.EndsWith("demo.gz", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "gz", [f1]));
            Assert.EndsWith("demo.tar.gz", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "gz", [f1, f2]));
            Assert.EndsWith("demo.tar.bz2", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "bz2", [sub]));
            Assert.EndsWith("demo.tar.xz", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "xz", [f1, f2]));
            Assert.EndsWith("demo.wim", ArchiveEngine.ResolveCompressOutputPath(tmp, "demo", "wim", [f1]));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public async Task NativeCore_AllTenFormats_And_ZipEncryption_RoundTrip()
    {
        if (!AngiTQToolbox.Core.Native.NativeCoreBridge.EnsureLoaded())
        {
            // Native DLL is built & verified on Windows x64 and Windows ARM64 CI runners
            return;
        }

        string tmp = Path.Combine(Path.GetTempPath(), $"angitq_native_rt_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            string srcFile = Path.Combine(tmp, "payload_中文.txt");
            string content = string.Concat(Enumerable.Repeat("AngiTQ-v3.0.2-NativeSpeedTest-0123456789\n", 128));
            File.WriteAllText(srcFile, content);

            string[] formats = ["zip", "7z", "tar", "tar.gz", "tar.bz2", "tar.xz", "gz", "bz2", "xz", "wim"];
            foreach (string fmt in formats)
            {
                string outArc = ArchiveEngine.ResolveCompressOutputPath(tmp, $"test_{fmt.Replace('.', '_')}", fmt, [srcFile]);
                var cRes = await ArchiveEngine.CompressAsync([srcFile], outArc, new CompressOptions(fmt, 5, "", fmt == "7z"));
                Assert.True(cRes.Success, $"Compress {fmt} failed: {cRes.Message}");
                Assert.True(File.Exists(outArc), $"Output archive missing for {fmt}");

                string extDir = Path.Combine(tmp, $"out_{fmt.Replace('.', '_')}");
                var eRes = await ArchiveEngine.ExtractAsync(outArc, extDir, new ExtractOptions(ExtractToSubfolder: false, NestedExtract: false));
                Assert.True(eRes.Success, $"Extract {fmt} failed: {eRes.Message}");

                var extractedFiles = Directory.GetFiles(extDir, "*", SearchOption.AllDirectories);
                Assert.True(extractedFiles.Length >= 1, $"No extracted files for {fmt}");
                Assert.Equal(content, File.ReadAllText(extractedFiles[0]));
            }

            // Encrypted ZIP (AES-256 & ZipCrypto) + Store level 0 + Encrypted 7z
            foreach (var (name, opts) in new (string, CompressOptions)[]
            {
                ("zip_aes256", new CompressOptions("zip", 5, "Secret123!", ZipEncryptionMode: "AES-256")),
                ("zip_crypto", new CompressOptions("zip", 3, "Secret123!", ZipEncryptionMode: "ZipCrypto")),
                ("zip_store", new CompressOptions("zip", 0, "", Method: "Copy")),
                ("7z_enc", new CompressOptions("7z", 5, "Secret123!", Solid: true, Method: "LZMA2")),
                ("7z_store", new CompressOptions("7z", 0, "", Solid: false))
            })
            {
                string ext = opts.Format;
                string arcPath = Path.Combine(tmp, $"{name}.{ext}");
                var cRes = await ArchiveEngine.CompressAsync([srcFile], arcPath, opts);
                Assert.True(cRes.Success, $"Compress {name} failed: {cRes.Message}");

                string outDir = Path.Combine(tmp, $"out_{name}");
                var eRes = await ArchiveEngine.ExtractAsync(arcPath, outDir, new ExtractOptions(Password: opts.Password, ExtractToSubfolder: false, NestedExtract: false));
                Assert.True(eRes.Success, $"Extract {name} failed: {eRes.Message}");

                string extracted = Directory.GetFiles(outDir, "*", SearchOption.AllDirectories).First();
                Assert.Equal(content, File.ReadAllText(extracted));
            }
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public async Task ArchiveEngine_SelectiveExtract_And_SmartUnwrap_WorkCorrectly()
    {
        string tmp = Path.Combine(Path.GetTempPath(), "AngiTQ_V302_Arc_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tmp);
        try
        {
            string srcRoot = Path.Combine(tmp, "bundle");
            string subA = Path.Combine(srcRoot, "docs");
            string subB = Path.Combine(srcRoot, "media");
            Directory.CreateDirectory(subA);
            Directory.CreateDirectory(subB);
            File.WriteAllText(Path.Combine(subA, "readme.txt"), "selective-target-content");
            File.WriteAllText(Path.Combine(subB, "ignore.bin"), "should-not-extract");

            string zipPath = Path.Combine(tmp, "bundle.zip");
            System.IO.Compression.ZipFile.CreateFromDirectory(srcRoot, zipPath, System.IO.Compression.CompressionLevel.Fastest, includeBaseDirectory: true);

            // 1. Selective extract only bundle/docs/readme.txt
            string selOut = Path.Combine(tmp, "sel_out");
            var selRes = await ArchiveEngine.ExtractSelectedEntriesAsync(zipPath, selOut, ["bundle/docs/readme.txt"]);
            Assert.True(selRes.Success, selRes.Message);
            var extracted = Directory.GetFiles(selOut, "*", SearchOption.AllDirectories);
            Assert.Single(extracted);
            Assert.Equal("selective-target-content", File.ReadAllText(extracted[0]));

            // 2. Smart unwrap eliminates bundle/bundle double nesting when ExtractToSubfolder = true
            string unwrapParent = Path.Combine(tmp, "unwrap_out");
            var extRes = await ArchiveEngine.ExtractAsync(zipPath, unwrapParent, new ExtractOptions(ExtractToSubfolder: true, NestedExtract: false, SmartUnwrapSingleFolder: true));
            Assert.True(extRes.Success, extRes.Message);
            Assert.True(File.Exists(Path.Combine(unwrapParent, "bundle", "docs", "readme.txt")));
            Assert.False(Directory.Exists(Path.Combine(unwrapParent, "bundle", "bundle")));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public void ArchiveEngine_ValidateSplitIntegrity_DetectsMissingPart()
    {
        string tmp = Path.Combine(Path.GetTempPath(), "AngiTQ_V302_Split_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tmp);
        try
        {
            // Write fake 7z header + part1 & part3 (missing part2!)
            byte[] header7z = [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C, 0, 4, 0, 0, 0, 0, 0x00, 0x00, 0x10, 0x00, 0, 0, 0, 0, 0x20, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
            string p1 = Path.Combine(tmp, "demo.7z.001");
            string p3 = Path.Combine(tmp, "demo.7z.003");
            File.WriteAllBytes(p1, header7z);
            File.WriteAllBytes(p3, new byte[64]);

            var smart = SplitArchiveAdvancedEngine.Reconstruct(p1);
            var (valid, err) = ArchiveEngine.ValidateSplitIntegrity(smart);
            Assert.False(valid);
            Assert.NotNull(err);
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public void RarCrossPrefixChainMatcher_MatchesCrossPrefixRar5Split()
    {
        string tmp = Path.Combine(Path.GetTempPath(), "AngiTQ_V302_RarChain_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tmp);
        try
        {
            // Minimal synthetic RAR5 v1 (vol=0, SPLIT_AFTER=0x02) + v2 (vol=1, SPLIT_BEFORE=0x01) with different prefixes
            byte[] BuildSyntheticRar5(ulong volNum, bool splitBefore, bool splitAfter, string entryName)
            {
                using var ms = new MemoryStream();
                // RAR5 magic
                ms.Write([0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00]);
                // Main archive header (type=1, flags=0, arcFlags=0x01 volume | 0x02 volNumPresent)
                byte[] mainBody = [0x01, 0x00, 0x03, (byte)volNum];
                ms.Write([0, 0, 0, 0]); // CRC placeholder
                ms.WriteByte((byte)mainBody.Length);
                ms.Write(mainBody);
                // File header (type=2, hFlags=0x02 dataArea | split flags)
                byte hFlags = (byte)(0x02 | (splitBefore ? 0x08 : 0) | (splitAfter ? 0x10 : 0));
                byte[] nameBytes = System.Text.Encoding.UTF8.GetBytes(entryName);
                using var fh = new MemoryStream();
                fh.WriteByte(0x02); // type = FILE
                fh.WriteByte(hFlags);
                fh.WriteByte(0x04); // dataSize = 4
                fh.WriteByte(0x00); // fileFlags
                fh.WriteByte(0x10); // unpackedSize
                fh.WriteByte(0x00); // attrs
                fh.WriteByte(0x00); // compInfo
                fh.WriteByte(0x00); // hostOS
                fh.WriteByte((byte)nameBytes.Length);
                fh.Write(nameBytes);
                byte[] fhBytes = fh.ToArray();
                ms.Write([0, 0, 0, 0]);
                ms.WriteByte((byte)fhBytes.Length);
                ms.Write(fhBytes);
                ms.Write([1, 2, 3, 4]);
                return ms.ToArray();
            }

            string f1 = Path.Combine(tmp, "alpha_001.bin");
            string f2 = Path.Combine(tmp, "beta_002.bin");
            File.WriteAllBytes(f1, BuildSyntheticRar5(0, false, true, "video.mkv"));
            File.WriteAllBytes(f2, BuildSyntheticRar5(1, true, false, "video.mkv"));

            var chain = RarCrossPrefixChainMatcher.AugmentRarSplitVolumes(f1, [f1], [f1, f2]);
            Assert.Equal(2, chain.Count);
            Assert.True(RarCrossPrefixChainMatcher.HasCrossPrefixParts(chain));
            Assert.Equal(f1, chain[0]);
            Assert.Equal(f2, chain[1]);
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public async Task NewToolEngines_Organizer_ImageBatch_Shredder_TextViewer_Logs_Work()
    {
        System.Text.Encoding.RegisterProvider(System.Text.CodePagesEncodingProvider.Instance);
        string tmp = Path.Combine(Path.GetTempPath(), "AngiTQ_V302_Tools_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tmp);
        try
        {
            // 1. FileOrganizerEngine + Undo
            string orgDir = Path.Combine(tmp, "org");
            Directory.CreateDirectory(orgDir);
            string docFile = Path.Combine(orgDir, "notes.txt");
            string imgFile = Path.Combine(orgDir, "pic.png");
            File.WriteAllText(docFile, "hello");
            using (var bmp = new SkiaSharp.SKBitmap(32, 24))
            {
                bmp.Erase(SkiaSharp.SKColors.CornflowerBlue);
                using var img = SkiaSharp.SKImage.FromBitmap(bmp);
                using var data = img.Encode(SkiaSharp.SKEncodedImageFormat.Png, 100);
                File.WriteAllBytes(imgFile, data.ToArray());
            }

            var plan = FileOrganizerEngine.BuildPlan(orgDir, FileOrganizerMode.ByFormat);
            Assert.Equal(2, plan.Count);
            var (undo, orgRes) = FileOrganizerEngine.ExecutePlan(plan);
            Assert.True(orgRes.Success);
            Assert.Equal(2, undo.Count);
            Assert.False(File.Exists(docFile));
            var undoRes = FileOrganizerEngine.UndoMoves(undo);
            Assert.True(undoRes.Success);
            Assert.True(File.Exists(docFile));
            Assert.True(File.Exists(imgFile));

            // 2. ImageBatchEngine (PNG -> JPG & BMP + resize)
            string batchOut = Path.Combine(tmp, "img_out");
            var jpgRes = await ImageBatchEngine.ProcessBatchAsync([imgFile], batchOut, new ImageBatchOptions("jpg", 85, MaxDimensionPx: 16, NamePrefix: "thumb_"));
            Assert.True(jpgRes.Success, jpgRes.Message);
            Assert.True(File.Exists(Path.Combine(batchOut, "thumb_pic.jpg")));
            var bmpRes = await ImageBatchEngine.ProcessBatchAsync([imgFile], batchOut, new ImageBatchOptions("bmp", 100, SequentialNumbering: true));
            Assert.True(bmpRes.Success, bmpRes.Message);
            Assert.True(File.Exists(Path.Combine(batchOut, "001.bmp")));

            // 3. BatchRenameEngine new tokens ({seq3}, {time}, {ext})
            var renamePlan = BatchRenameEngine.BuildPlan([docFile], new BatchRenameOptions(Template: "item_{seq3}_{ext}"));
            Assert.Single(renamePlan);
            Assert.Equal("item_001_txt.txt", renamePlan[0].NewName);

            // 4. TextViewerEngine GBK roundtrip + Search + Save
            string gbkFile = Path.Combine(tmp, "gbk_sample.txt");
            TextViewerEngine.SaveTextFile(gbkFile, "你好AngiTQ工具箱v3.0.2\n第二行测试关键词XYZ", "GBK (CP936)");
            var chunk = TextViewerEngine.ReadTextChunk(gbkFile, 0, "GBK (CP936)");
            Assert.Contains("你好AngiTQ工具箱v3.0.2", chunk.Text);
            var (matches, firstPage, _) = TextViewerEngine.SearchInFile(gbkFile, "关键词XYZ", "GBK (CP936)");
            Assert.Equal(1, matches);
            Assert.Equal(0, firstPage);

            // 5. SecureShredderEngine 3-pass DoD permanently deletes target
            string secretFile = Path.Combine(tmp, "secret.dat");
            File.WriteAllBytes(secretFile, new byte[4096]);
            var shredRes = await SecureShredderEngine.ShredPathsAsync([secretFile], ShredPassMode.ThreePassDoD);
            Assert.True(shredRes.Success, shredRes.Message);
            Assert.False(File.Exists(secretFile));

            // 6. TroubleshootLogEngine
            TroubleshootLogEngine.Info("UnitTest", "v3.0.2 diagnostics ok");
            string logExport = Path.Combine(tmp, "diag.txt");
            TroubleshootLogEngine.ExportToFile(logExport);
            Assert.Contains("v3.0.2 diagnostics ok", File.ReadAllText(logExport));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public async Task ConflictDialogEngines_AutoRename_StagingMerge_And_RepeatedExtractDetection_WorkEndToEnd()
    {
        string tmp = Path.Combine(Path.GetTempPath(), "AngiTQ_ConflictTest_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tmp);
        try
        {
            // 1. Android-parity GenerateAutoRenameName ("name - 副本.ext", "name - 副本 (2).ext")
            string existingFile = Path.Combine(tmp, "report.txt");
            File.WriteAllText(existingFile, "v1");
            string firstCopy = FileOperationsEngine.GenerateAutoRenameName(tmp, "report.txt");
            Assert.Equal("report - 副本.txt", firstCopy);
            File.WriteAllText(Path.Combine(tmp, firstCopy), "v2");
            string secondCopy = FileOperationsEngine.GenerateAutoRenameName(tmp, "report.txt");
            Assert.Equal("report - 副本 (2).txt", secondCopy);

            // ValidateFileName rejects illegal characters
            Assert.NotNull(FileOperationsEngine.ValidateFileName(""));
            Assert.NotNull(FileOperationsEngine.ValidateFileName("a/b"));
            Assert.Null(FileOperationsEngine.ValidateFileName("新建文件夹"));

            // 2. MergeDirectoryWithConflictStrategy (Skip & Rename)
            string targetDir = Path.Combine(tmp, "merge_target");
            Directory.CreateDirectory(targetDir);
            File.WriteAllText(Path.Combine(targetDir, "keep.txt"), "OLD_CONTENT");

            string stageSkip = Path.Combine(tmp, "stage_skip");
            Directory.CreateDirectory(stageSkip);
            File.WriteAllText(Path.Combine(stageSkip, "keep.txt"), "NEW_SHOULD_SKIP");
            File.WriteAllText(Path.Combine(stageSkip, "added.txt"), "NEW_ADDED");
            FileOperationsEngine.MergeDirectoryWithConflictStrategy(stageSkip, targetDir, ConflictStrategy.Skip);
            Assert.Equal("OLD_CONTENT", File.ReadAllText(Path.Combine(targetDir, "keep.txt")));
            Assert.Equal("NEW_ADDED", File.ReadAllText(Path.Combine(targetDir, "added.txt")));

            string stageRename = Path.Combine(tmp, "stage_rename");
            Directory.CreateDirectory(stageRename);
            File.WriteAllText(Path.Combine(stageRename, "keep.txt"), "NEW_RENAMED");
            FileOperationsEngine.MergeDirectoryWithConflictStrategy(stageRename, targetDir, ConflictStrategy.Rename);
            Assert.Equal("OLD_CONTENT", File.ReadAllText(Path.Combine(targetDir, "keep.txt")));
            Assert.Equal("NEW_RENAMED", File.ReadAllText(Path.Combine(targetDir, "keep - 副本.txt")));

            // 3. Repeated extraction of wrapped ZIP triggers DetectExtractConflictsAsync & honors Skip / Rename!
            string zipPath = Path.Combine(tmp, "sample_wrapped.zip");
            using (var zip = System.IO.Compression.ZipFile.Open(zipPath, System.IO.Compression.ZipArchiveMode.Create))
            {
                var entry = zip.CreateEntry("sample_wrapped/hello.txt");
                using var sw = new StreamWriter(entry.Open());
                sw.Write("ORIGINAL_ARCHIVE_DATA");
            }

            string outRoot = Path.Combine(tmp, "extract_out");
            Directory.CreateDirectory(outRoot);
            var firstExtract = await ArchiveEngine.ExtractAsync(zipPath, outRoot, new ExtractOptions(
                ExtractToSubfolder: true, NestedExtract: true, SmartUnwrapSingleFolder: true, AutoTryPasswordBook: false));
            Assert.True(firstExtract.Success, firstExtract.Message);
            string extractedFile = Path.Combine(outRoot, "sample_wrapped", "hello.txt");
            Assert.True(File.Exists(extractedFile));
            File.WriteAllText(extractedFile, "USER_EDITED");

            // Re-detect conflicts with smart-unwrap enabled -> MUST detect hello.txt!
            var detected = await ArchiveEngine.DetectExtractConflictsAsync(zipPath, outRoot, extractToSubfolder: true, smartUnwrapSingleFolder: true);
            Assert.True(detected.HasConflicts);
            Assert.Contains("hello.txt", detected.SampleNames);

            // Re-extract with Skip -> MUST preserve USER_EDITED
            var skipRes = await ArchiveEngine.ExtractAsync(zipPath, outRoot, new ExtractOptions(
                ExtractToSubfolder: true, NestedExtract: true, SmartUnwrapSingleFolder: true, AutoTryPasswordBook: false,
                ConflictStrategy: ConflictStrategy.Skip));
            Assert.True(skipRes.Success, skipRes.Message);
            Assert.Equal("USER_EDITED", File.ReadAllText(extractedFile));

            // Re-extract with Rename -> MUST keep USER_EDITED and create "hello - 副本.txt"
            var renameRes = await ArchiveEngine.ExtractAsync(zipPath, outRoot, new ExtractOptions(
                ExtractToSubfolder: true, NestedExtract: true, SmartUnwrapSingleFolder: true, AutoTryPasswordBook: false,
                ConflictStrategy: ConflictStrategy.Rename));
            Assert.True(renameRes.Success, renameRes.Message);
            Assert.Equal("USER_EDITED", File.ReadAllText(extractedFile));
            string copyFile = Path.Combine(outRoot, "sample_wrapped", "hello - 副本.txt");
            Assert.True(File.Exists(copyFile));
            Assert.Equal("ORIGINAL_ARCHIVE_DATA", File.ReadAllText(copyFile));

            // 4. Batch extract to SAME folder does NOT create extra per-archive subfolders
            string sameRoot = Path.Combine(tmp, "batch_same_root");
            string sameDateDir = Path.Combine(sameRoot, DateTime.Now.ToString("yyyy-MM-dd"));
            Directory.CreateDirectory(sameDateDir);
            var sameRes = await ArchiveEngine.ExtractAsync(zipPath, sameDateDir, new ExtractOptions(
                ExtractToSubfolder: false, NestedExtract: true, SmartUnwrapSingleFolder: false, AutoTryPasswordBook: false));
            Assert.True(sameRes.Success, sameRes.Message);
            Assert.True(File.Exists(Path.Combine(sameDateDir, "sample_wrapped", "hello.txt")));
            Assert.False(Directory.Exists(Path.Combine(sameDateDir, "sample_wrapped", "sample_wrapped")));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public async Task ExtractAsync_WhenFailedOrCorrupt_LeavesNoExtraFolder()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq-test-nopollute-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            // Fake encrypted/corrupt archive that fails extraction
            string badZip = Path.Combine(tmp, "locked_secret.zip");
            File.WriteAllBytes(badZip, [0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x01, 0x00, 0x00, 0x00, 0xFF, 0xFF]);
            string outRoot = Path.Combine(tmp, "out");
            Directory.CreateDirectory(outRoot);

            var res = await ArchiveEngine.ExtractAsync(badZip, outRoot, new ExtractOptions(
                Password: "wrong_password",
                ExtractToSubfolder: true,
                NestedExtract: true,
                SmartUnwrapSingleFolder: true,
                AutoTryPasswordBook: false));

            Assert.False(res.Success);
            Assert.False(Directory.Exists(Path.Combine(outRoot, "locked_secret")));
            Assert.Empty(Directory.EnumerateFileSystemEntries(outRoot));
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }

    [Fact]
    public void FfmpegLocator_ApplyOfflineProtocolArgs_EnforcesLocalOnlyProtocols()
    {
        var args = new List<string>();
        FfmpegLocator.ApplyOfflineProtocolArgs(args);
        Assert.Equal(["-protocol_whitelist", "file,pipe"], args);
    }

    [Fact]
    public void FfmpegProgressTracker_ParsesDurationAndTrimmedProgressAccurately()
    {
        // Full transcode: 100s input, 25s processed -> 25%
        var fullTracker = new FfmpegProgressTracker();
        Assert.False(fullTracker.TryProcessStderrLine("  Duration: 00:01:40.00, start: 0.000000, bitrate: 1500 kb/s", out _, out _));
        Assert.True(fullTracker.TryProcessStderrLine("frame=  600 fps= 60 q=23.0 size= 2048kB time=00:00:25.00 bitrate= 671.0kbits/s speed=2.50x", out float p1, out string s1));
        Assert.InRange(p1, 0.24f, 0.26f);
        Assert.Contains("25%", s1);
        Assert.Contains("2.50x", s1);

        // Monotonic guard: stale/out-of-order lower timestamp never drops progress backward
        Assert.True(fullTracker.TryProcessStderrLine("frame=  500 time=00:00:10.00 speed=2.10x", out float pMonotonic, out _));
        Assert.Equal(p1, pMonotonic);

        // Trimmed transcode: -ss 00:00:10 -to 00:00:30 on 100s clip -> target 20s, time=10s -> 50%
        var trimTracker = new FfmpegProgressTracker(startTime: "00:00:10", endTime: "00:00:30");
        trimTracker.TryProcessStderrLine("  Duration: 00:01:40.00, start: 0.000000", out _, out _);
        Assert.Equal(20.0, trimTracker.TargetDurationSeconds);
        Assert.True(trimTracker.TryProcessStderrLine("frame=  240 time=00:00:10.00 speed=1.80x", out float pTrim, out string sTrim));
        Assert.InRange(pTrim, 0.49f, 0.51f);
        Assert.Contains("50%", sTrim);

        // Explicit -t duration (e.g., VideoToAnim 5s clip): target clamped to min(explicit, remaining)
        var animTracker = new FfmpegProgressTracker(startTime: "00:00:10", explicitDurationSeconds: 5.0);
        animTracker.TryProcessStderrLine("  Duration: 00:01:00.00, start: 0.000000", out _, out _);
        Assert.Equal(5.0, animTracker.TargetDurationSeconds);
        Assert.True(animTracker.TryProcessStderrLine("frame=   60 time=00:00:04.00 speed=1.20x", out float pAnim, out _));
        Assert.InRange(pAnim, 0.79f, 0.81f);

        // Multi-stream muxing (Bilibili): keeps max input duration
        var muxTracker = new FfmpegProgressTracker();
        muxTracker.TryProcessStderrLine("  Duration: 00:02:00.00, start: 0.000000", out _, out _);
        muxTracker.TryProcessStderrLine("  Duration: 00:02:00.50, start: 0.000000", out _, out _);
        Assert.Equal(120.5, muxTracker.TargetDurationSeconds);
    }

    [Fact]
    public async Task ThumbnailEngine_BgraFastPath_And_MtimeCacheInvalidation_Work()
    {
        string tmp = Path.Combine(Path.GetTempPath(), $"angitq-thumb-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tmp);
        try
        {
            ThumbnailEngine.ClearCache();
            string imgPath = Path.Combine(tmp, "sample.png");
            using (var bmp1 = new SkiaSharp.SKBitmap(64, 64))
            {
                bmp1.Erase(SkiaSharp.SKColors.Red);
                using var img = SkiaSharp.SKImage.FromBitmap(bmp1);
                using var data = img.Encode(SkiaSharp.SKEncodedImageFormat.Png, 90);
                File.WriteAllBytes(imgPath, data.ToArray());
            }

            var thumb1 = await ThumbnailEngine.GetFileThumbnailBgraAsync(imgPath, 32);
            Assert.NotNull(thumb1);
            Assert.Equal(32, thumb1.Value.Width);
            Assert.Equal(32, thumb1.Value.Height);
            // Red in Premul BGRA8888: B=0, G=0, R=255, A=255
            Assert.Equal(255, thumb1.Value.Pixels[2]);
            Assert.Equal(0, thumb1.Value.Pixels[0]);

            // Overwrite image in-place with Blue and bump timestamp -> cache key MUST miss and return Blue!
            using (var bmp2 = new SkiaSharp.SKBitmap(64, 64))
            {
                bmp2.Erase(SkiaSharp.SKColors.Blue);
                using var img = SkiaSharp.SKImage.FromBitmap(bmp2);
                using var data = img.Encode(SkiaSharp.SKEncodedImageFormat.Png, 90);
                File.WriteAllBytes(imgPath, data.ToArray());
            }
            File.SetLastWriteTimeUtc(imgPath, DateTime.UtcNow.AddSeconds(5));

            var thumb2 = await ThumbnailEngine.GetFileThumbnailBgraAsync(imgPath, 32);
            Assert.NotNull(thumb2);
            // Blue in Premul BGRA8888: B=255, G=0, R=0, A=255
            Assert.Equal(255, thumb2.Value.Pixels[0]);
            Assert.Equal(0, thumb2.Value.Pixels[2]);
        }
        finally
        {
            Directory.Delete(tmp, true);
        }
    }
}
