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
            using (var bmp = new SKBitmap(64, 48))
            {
                for (int y = 0; y < 48; y++)
                    for (int x = 0; x < 64; x++)
                        bmp.SetPixel(x, y, new SKColor((byte)(x * 4), (byte)(y * 5), (byte)((x + y) % 255), 255));
                using var img = SKImage.FromBitmap(bmp);
                using var data = img.Encode(SKEncodedImageFormat.Png, 100);
                File.WriteAllBytes(orig, data.ToArray());
            }

            foreach (var algo in Enum.GetValues<ConfusionAlgorithm>())
            {
                string enc = Path.Combine(tmp, $"{algo}_enc.png");
                string dec = Path.Combine(tmp, $"{algo}_dec.png");
                Assert.True(await ImageConfusionEngine.ProcessImageAsync(orig, enc, algo, decrypt: false));
                Assert.True(await ImageConfusionEngine.ProcessImageAsync(enc, dec, algo, decrypt: true));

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
}
