using WeiWeiSignIn.Win.Core;
using Xunit;

namespace WeiWeiSignIn.Win.Tests;

public sealed class FenceLocationPickerTests
{
    [Fact]
    public void PickAlwaysStaysWithin80PercentFenceRadiusAndSpreads()
    {
        var fence = new FdmFence("甘肃省兰州市榆中县夏官营镇", 104.156300, 35.943200, 200.0);
        var rng = new Random(42);
        var distinctCoords = new HashSet<(double, double)>();

        for (var i = 0; i < 500; i++)
        {
            var loc = FenceLocationPicker.Pick([fence], rng);
            var dist = FenceLocationPicker.DistanceMeters(fence.Longitude, fence.Latitude, loc.Longitude, loc.Latitude);
            Assert.True(dist <= fence.Radius * 0.80 + 2.0, $"Point {i} exceeded 80% radius: {dist:F2}m");
            Assert.Equal(fence.Address, loc.Address);
            distinctCoords.Add((loc.Longitude, loc.Latitude));
        }

        Assert.True(distinctCoords.Count > 450, $"Expected well-spread random points, got {distinctCoords.Count}");
    }

    [Fact]
    public void PickZeroRadiusFallsBackToCenter()
    {
        var fence = new FdmFence("宿舍楼", 104.1563, 35.9432, 0.0);
        var loc = FenceLocationPicker.Pick([fence], new Random(1));
        Assert.Equal(104.1563, loc.Longitude);
        Assert.Equal(35.9432, loc.Latitude);
    }

    [Fact]
    public void PickEmptyFencesThrows()
    {
        Assert.Throws<InvalidOperationException>(() => FenceLocationPicker.Pick([]));
    }
}
