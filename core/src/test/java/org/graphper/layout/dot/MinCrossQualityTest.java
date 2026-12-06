/*
 * Copyright 2022 The graph-support project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.graphper.layout.dot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.graphper.api.Graphviz;
import org.graphper.api.Graphviz.GraphvizBuilder;
import org.graphper.api.Node;
import org.graphper.api.attributes.Layout;
import org.graphper.def.Curves;
import org.graphper.def.FlatPoint;
import org.graphper.draw.DrawGraph;
import org.graphper.draw.LineDrawProp;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Guards how well {@link Layout#DOT} avoids edge crossings, which the unit tests of the crossing
 * minimization steps cannot see: they check each step on small graphs, not what the steps achieve
 * together on a large one.
 *
 * <p>It lays out seeded random graphs shaped like class diagrams, a few inheritance trees plus
 * looser references, and counts the pairs of routed edges that cross. The limits are the counts of
 * the current implementation with about ten percent of room, so a small change in routing passes
 * while a real regression fails: before the median sort could pass nodes without a median and the
 * iterations kept the best order, these graphs had 17 to 34 percent more crossings. Lower a limit
 * when an improvement brings its count down.
 */
public class MinCrossQualityTest {

  private static final int GRAPHS_PER_SIZE = 5;

  private static final int SEGMENTS_PER_CURVE = 12;

  @ParameterizedTest
  @CsvSource({"40, 160", "80, 712", "150, 1942"})
  public void randomClassDiagramsStayBelowTheRecordedCrossings(int nodeCount, int limit)
      throws Exception {
    int crossings = totalCrossings(nodeCount);

    Assertions.assertTrue(crossings <= limit,
                          () -> GRAPHS_PER_SIZE + " graphs of " + nodeCount + " nodes have "
                              + crossings + " edge crossings, the limit is " + limit);
  }

  private static int totalCrossings(int nodeCount) throws Exception {
    int total = 0;
    for (int seed = 0; seed < GRAPHS_PER_SIZE; seed++) {
      DrawGraph drawGraph = Layout.DOT.getLayoutEngine().layout(classDiagram(nodeCount, seed));
      total += crossings(drawGraph);
    }
    return total;
  }

  /**
   * About half of the nodes extend an earlier node, and further edges join random pairs until there
   * are 1.4 edges per node. Box sizes range from a bare name to a class with a dozen members.
   */
  private static Graphviz classDiagram(int nodeCount, long seed) {
    Random random = new Random(seed);
    GraphvizBuilder graph = Graphviz.digraph();
    Node[] nodes = new Node[nodeCount];
    for (int i = 0; i < nodeCount; i++) {
      nodes[i] = Node.builder()
          .label("")
          .fixedSize(true)
          .width((80 + random.nextInt(170)) / 72.0)
          .height((36 + 14 * random.nextInt(13)) / 72.0)
          .build();
      graph.addNode(nodes[i]);
    }

    Set<Long> linked = new HashSet<>();
    int edges = 0;
    for (int child = 1; child < nodeCount; child++) {
      if (random.nextBoolean()) {
        int parent = random.nextInt(child);
        linked.add(pairKey(parent, child, nodeCount));
        graph.addLine(nodes[parent], nodes[child]);
        edges++;
      }
    }
    while (edges < nodeCount * 1.4) {
      int from = random.nextInt(nodeCount);
      int to = random.nextInt(nodeCount);
      if (from != to && linked.add(pairKey(from, to, nodeCount))) {
        graph.addLine(nodes[from], nodes[to]);
        edges++;
      }
    }
    return graph.build();
  }

  /** The same key for both directions, so a pair of nodes gets at most one edge. */
  private static long pairKey(int a, int b, int nodeCount) {
    return (long) Math.min(a, b) * nodeCount + Math.max(a, b);
  }

  /** The pairs of edges whose routed paths properly cross, curves flattened into segments. */
  private static int crossings(DrawGraph drawGraph) {
    List<List<FlatPoint>> paths = new ArrayList<>();
    for (LineDrawProp line : drawGraph.lines()) {
      paths.add(flatten(line));
    }

    int crossings = 0;
    for (int i = 0; i < paths.size(); i++) {
      for (int j = i + 1; j < paths.size(); j++) {
        if (cross(paths.get(i), paths.get(j))) {
          crossings++;
        }
      }
    }
    return crossings;
  }

  /**
   * The points of a line as its SVG path draws them: the start, then either cubic Bezier segments
   * of three points each, or the corners of a polyline.
   */
  private static List<FlatPoint> flatten(LineDrawProp line) {
    FlatPoint start = line.getStart() != null ? line.getStart() : line.get(0);
    List<FlatPoint> path = new ArrayList<>();
    path.add(start);

    if (!line.isBesselCurve() || (line.size() - 1) % 3 != 0) {
      path.addAll(line.subList(1, line.size()));
      return path;
    }

    FlatPoint from = start;
    for (int i = 1; i + 2 < line.size(); i += 3) {
      FlatPoint to = line.get(i + 2);
      for (int s = 1; s <= SEGMENTS_PER_CURVE; s++) {
        double t = (double) s / SEGMENTS_PER_CURVE;
        path.add(Curves.besselEquationCalc(t, from, line.get(i), line.get(i + 1), to));
      }
      from = to;
    }
    return path;
  }

  private static boolean cross(List<FlatPoint> first, List<FlatPoint> second) {
    for (int i = 1; i < first.size(); i++) {
      for (int j = 1; j < second.size(); j++) {
        if (segmentsCross(first.get(i - 1), first.get(i), second.get(j - 1), second.get(j))) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Whether the segments cross at a point inside both. Touching does not count, so two edges that
   * meet at the node they share are not a crossing.
   */
  private static boolean segmentsCross(FlatPoint a, FlatPoint b, FlatPoint c, FlatPoint d) {
    return side(c, d, a) * side(c, d, b) < 0 && side(a, b, c) * side(a, b, d) < 0;
  }

  /** The sign of the turn from the line through p and q to point r, zero when nearly straight. */
  private static int side(FlatPoint p, FlatPoint q, FlatPoint r) {
    double turn = (q.getX() - p.getX()) * (r.getY() - p.getY())
        - (q.getY() - p.getY()) * (r.getX() - p.getX());
    return Math.abs(turn) < 1e-6 ? 0 : (int) Math.signum(turn);
  }
}
