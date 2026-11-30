import com.enviroapps.eapharmics.regression.MultipleRegression;
import com.enviroapps.eapharmics.regression.SingleRegression;
import com.enviroapps.eapharmics.vo.newstudy.RegressionDataVO;
import com.enviroapps.eapharmics.vo.newstudy.RegressionInputVO;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs eSTAR's own SingleRegression / MultipleRegression on cases read from stdin and writes their outputs as JSON
 * lines (doubles in Java's shortest round-trip form). Input, one case per block:
 *   CASE <id> SINGLE|MULTIPLE <lower|-> <upper|->
 *   P <batch> <interval> <value>
 *   END
 */
public class LegacyHarness {
    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        String id = null, kind = null;
        Double lower = null, upper = null;
        Map<String, List<RegressionInputVO>> batches = new LinkedHashMap<>();
        while ((line = in.readLine()) != null) {
            String[] f = line.trim().split("\\s+");
            if (f[0].equals("CASE")) {
                id = f[1]; kind = f[2];
                lower = f[3].equals("-") ? null : Double.valueOf(f[3]);
                upper = f[4].equals("-") ? null : Double.valueOf(f[4]);
                batches = new LinkedHashMap<>();
            } else if (f[0].equals("P")) {
                batches.computeIfAbsent(f[1], k -> new ArrayList<>()).add(
                        new RegressionInputVO(lower, upper, f[1], Integer.parseInt(f[2]), Double.valueOf(f[3])));
            } else if (f[0].equals("END")) {
                StringBuilder out = new StringBuilder("{\"id\":\"" + id + "\",\"batches\":[");
                List<List<RegressionDataVO>> rows = new ArrayList<>();
                if (kind.equals("SINGLE")) {
                    SingleRegression s = new SingleRegression();
                    s.processSingleRegression(batches.values().iterator().next(), null);
                    rows.add(s.getRegressionResults());
                } else {
                    MultipleRegression m = new MultipleRegression();
                    m.processMultipleRegression(new ArrayList<>(batches.values()), null);
                    rows.addAll(m.getRegressionResults());
                }
                List<String> names = new ArrayList<>(batches.keySet());
                for (int b = 0; b < rows.size(); b++) {
                    List<RegressionDataVO> r = rows.get(b);
                    RegressionDataVO first = r.get(0);
                    out.append(b == 0 ? "" : ",").append("{\"batch\":\"").append(names.get(b)).append("\"")
                       .append(",\"slope\":").append(num(first.getSlope()))
                       .append(",\"intercept\":").append(num(first.getIntercept()))
                       .append(",\"rSquared\":").append(num(first.getRSquare()))
                       .append(",\"pSlopes\":").append(num(first.getPSlope()))
                       .append(",\"pIntercepts\":").append(num(first.getPIntercept()))
                       .append(",\"rows\":[");
                    for (int i = 0; i < r.size(); i++) {
                        RegressionDataVO v = r.get(i);
                        out.append(i == 0 ? "" : ",").append("[").append(v.getInterval()).append(",")
                           .append(num(v.getRegression())).append(",").append(num(v.getLowerBand())).append(",")
                           .append(num(v.getUpperBand())).append(",\"").append(v.getOkFlag()).append("\"]");
                    }
                    out.append("]}");
                }
                System.out.println(out.append("]}"));
            }
        }
    }

    private static String num(Double d) {
        return d == null ? "null" : (d.isNaN() || d.isInfinite()) ? "\"" + d + "\"" : Double.toString(d);
    }
}
