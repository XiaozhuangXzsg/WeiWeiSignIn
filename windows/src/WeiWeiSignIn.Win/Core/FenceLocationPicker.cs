namespace WeiWeiSignIn.Win.Core;

public sealed record ResolvedFenceLocation(
    double Longitude,
    double Latitude,
    string Address,
    string SourceLabel
);

/// <summary>
/// 电脑端专用纯围栏随机点生成器（BD-09 坐标系，无需 GPS）：
/// 在任务下发的官方查寝围栏 80% 安全半径内按面积均匀随机采样，确保每次落点合法且不僵硬重合。
/// </summary>
public static class FenceLocationPicker
{
    public static ResolvedFenceLocation Pick(IReadOnlyList<FdmFence> fences, Random? rng = null)
    {
        if (fences.Count == 0)
        {
            throw new InvalidOperationException("当前查寝任务未返回有效定位围栏，无法生成打卡坐标");
        }

        rng ??= Random.Shared;
        var validFences = fences.Where(f => f.Radius > 0).ToList();
        var chosen = validFences.Count > 0 ? validFences[rng.Next(validFences.Count)] : fences[0];

        if (chosen.Radius <= 0)
        {
            return new ResolvedFenceLocation(
                Longitude: Math.Round(chosen.Longitude, 6),
                Latitude: Math.Round(chosen.Latitude, 6),
                Address: string.IsNullOrWhiteSpace(chosen.Address) ? "兰州大学榆中校区" : chosen.Address,
                SourceLabel: "围栏中心点(BD-09)"
            );
        }

        // 极坐标面积均匀分布：r = 0.8 * R * sqrt(u), theta in [0, 2pi)
        var maxR = chosen.Radius * 0.80;
        var distMeters = maxR * Math.Sqrt(rng.NextDouble());
        var theta = rng.NextDouble() * 2.0 * Math.PI;

        var dLat = distMeters * Math.Cos(theta) / 111_320.0;
        var cosLat = Math.Cos(chosen.Latitude * Math.PI / 180.0);
        var dLng = distMeters * Math.Sin(theta) / (111_320.0 * Math.Max(0.01, cosLat));

        var lat = Math.Round(chosen.Latitude + dLat, 6);
        var lng = Math.Round(chosen.Longitude + dLng, 6);
        var addr = string.IsNullOrWhiteSpace(chosen.Address) ? "兰州大学榆中校区" : chosen.Address;

        return new ResolvedFenceLocation(lng, lat, addr, "围栏随机点(BD-09)");
    }

    /// <summary>Haversine 球面距离（米），用于单元测试校验采样落点严格位于围栏内。</summary>
    public static double DistanceMeters(double lng1, double lat1, double lng2, double lat2)
    {
        const double R = 6_371_000.0;
        static double Rad(double d) => d * Math.PI / 180.0;
        var dLat = Rad(lat2 - lat1);
        var dLng = Rad(lng2 - lng1);
        var a = Math.Sin(dLat / 2) * Math.Sin(dLat / 2) +
                Math.Cos(Rad(lat1)) * Math.Cos(Rad(lat2)) *
                Math.Sin(dLng / 2) * Math.Sin(dLng / 2);
        return 2 * R * Math.Atan2(Math.Sqrt(a), Math.Sqrt(1 - a));
    }
}
