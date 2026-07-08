import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.*;
import java.util.List;
import javax.sound.sampled.*;

public class Minesweeper3D extends JPanel implements ActionListener {

    enum Difficulty {
        EASY("Easy", 6, 6, 5),
        MEDIUM("Medium", 8, 8, 10),
        HARD("Hard", 10, 10, 18),
        EXPERT("Expert", 12, 12, 28);

        final String label;
        final int rows, cols, mines;
        Difficulty(String label, int rows, int cols, int mines) {
            this.label = label;
            this.rows = rows;
            this.cols = cols;
            this.mines = mines;
        }
    }

    final int ROWS;
    final int COLS;
    final int MINES;

    static final double BOARD_AREA   = 8.0;   
    static final double MIN_ROOM_H   = 6.0;   

    final double CELL_SIZE;
    final double BOARD_W;    
    final double BOARD_H;    
    final double ROOM_WIDTH;  
    final double ROOM_HEIGHT; 
    static final double ROOM_DEPTH = 12.0;
    static final double WALL_Z     = ROOM_DEPTH;
    final double WALL_BOTTOM;   
    final double WALL_LEFT;    
    static final double EYE_HEIGHT = 1.7;
    static final double MOVE_SPEED = 4.0;
    static final double MOUSE_SENS = 0.0028;
    static final double FOV_SCALE  = 480;


    boolean[][] mine;
    boolean[][] revealed;
    boolean[][] flagged;
    int[][] adjacent;
    boolean minesPlaced = false;
    boolean gameOver = false;
    boolean win = false;
    String message = "Walk up to the wall and fire your laser at a cell. Left click = reveal, Right click = flag.";

    
    double camX;
    double camY = EYE_HEIGHT;
    double camZ = 1.5;
    double yaw = 0;     
    double pitch = 0;

    Set<Integer> keysDown = Collections.synchronizedSet(new HashSet<>());
    Robot robot;
    boolean mouseControlActive = true;
    Point lastWarp = null;

    javax.swing.Timer timer;
    long lastNano = System.nanoTime();

    long laserFlashUntil = 0;
    double lastHitX, lastHitY;
    boolean lastHitOnWall = false;

    BufferedImage framebuffer;
    int[]   fbPixels;
    float[] zbuffer;
    int fbW = -1, fbH = -1;

    long explosionStartMs = -1;
    static final int EXPLOSION_DURATION_MS = 1800;
    Random explRng = new Random();
    float[][] particles = new float[0][];


    boolean muted = false;
    float volume = 0.8f;  

    JFrame parentFrame = null;

    Difficulty difficulty;

    Runnable onBackToMenu = null;

    public Minesweeper3D(Difficulty difficulty) {
        this.difficulty = difficulty;
        this.ROWS = difficulty.rows;
        this.COLS = difficulty.cols;
        this.MINES = difficulty.mines;
        this.CELL_SIZE   = BOARD_AREA / Math.max(ROWS, COLS);
        this.BOARD_W     = COLS * CELL_SIZE;
        this.BOARD_H     = ROWS * CELL_SIZE;
        this.ROOM_WIDTH  = BOARD_W + 2 * WALL_PADDING;
        this.ROOM_HEIGHT = Math.max(BOARD_H + 2 * WALL_PADDING, MIN_ROOM_H);
        this.WALL_BOTTOM = (ROOM_HEIGHT - BOARD_H) / 2.0;
        this.WALL_LEFT   = (ROOM_WIDTH  - BOARD_W) / 2.0;

        this.mine = new boolean[ROWS][COLS];
        this.revealed = new boolean[ROWS][COLS];
        this.flagged = new boolean[ROWS][COLS];
        this.adjacent = new int[ROWS][COLS];
        this.camX = ROOM_WIDTH / 2.0;

        setPreferredSize(new Dimension(1000, 700));
        setBackground(Color.BLACK);
        setFocusable(true);

        try {
            robot = new Robot();
        } catch (AWTException e) {
            robot = null;
        }

        setCursor(getToolkit().createCustomCursor(
                new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB),
                new Point(0, 0), "blank"));

        addKeyListener(new KeyAdapter() {
            public void keyPressed(KeyEvent e) {
                keysDown.add(e.getKeyCode());
                if (e.getKeyCode() == KeyEvent.VK_R) {
                    resetGame();
                }
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    mouseControlActive = !mouseControlActive;
                }
                if (e.getKeyCode() == KeyEvent.VK_M && onBackToMenu != null) {
                    mouseControlActive = false;
                    onBackToMenu.run();
                }
                if (e.getKeyCode() == KeyEvent.VK_U) {
                    muted = !muted;
                }
                if (e.getKeyCode() == KeyEvent.VK_F && parentFrame != null) {
                    toggleFullscreen(parentFrame);
                }
            }
            public void keyReleased(KeyEvent e) {
                keysDown.remove(e.getKeyCode());
            }
        });

        addMouseListener(new MouseAdapter() {
            public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
                if (!mouseControlActive) {
                    mouseControlActive = true;
                    return;
                }
                if (SwingUtilities.isLeftMouseButton(e)) {
                    fireLaser(false);
                } else if (SwingUtilities.isRightMouseButton(e)) {
                    fireLaser(true);
                }
            }
        });

        addMouseMotionListener(new MouseMotionAdapter() {
            public void mouseMoved(MouseEvent e)   { handleMouseMove(e); }
            public void mouseDragged(MouseEvent e) { handleMouseMove(e); }
        });

        timer = new javax.swing.Timer(16, this);
        timer.start();
    }

    void resetGame() {
        mine = new boolean[ROWS][COLS];
        revealed = new boolean[ROWS][COLS];
        flagged = new boolean[ROWS][COLS];
        adjacent = new int[ROWS][COLS];
        minesPlaced = false;
        gameOver = false;
        win = false;
        explosionStartMs = -1;
        particles = new float[0][];
        message = "New board! Walk up and fire your laser at a cell.";
        camX = ROOM_WIDTH / 2.0;
        camY = EYE_HEIGHT;
        camZ = 1.5;
        yaw = 0;
        pitch = 0;
    }

    void handleMouseMove(MouseEvent e) {
        if (!mouseControlActive || robot == null) return;
        Point center = new Point(getWidth() / 2, getHeight() / 2);
        SwingUtilities.convertPointToScreen(center, this);
        Point onScreen = e.getLocationOnScreen();

        if (lastWarp != null && Math.abs(onScreen.x - lastWarp.x) < 1 && Math.abs(onScreen.y - lastWarp.y) < 1) {
            lastWarp = null;
            return;
        }

        int dx = onScreen.x - center.x;
        int dy = onScreen.y - center.y;

        yaw += dx * MOUSE_SENS;
        pitch -= dy * MOUSE_SENS;
        pitch = clamp(pitch, -1.3, 1.3);

        robot.mouseMove(center.x, center.y);
        lastWarp = center;
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public void actionPerformed(ActionEvent e) {
        long now = System.nanoTime();
        double dt = (now - lastNano) / 1_000_000_000.0;
        lastNano = now;
        dt = Math.min(dt, 0.05);

        update(dt);
        repaint();
    }

    void update(double dt) {
        updateParticles((float)dt);
        double forwardX = Math.sin(yaw);
        double forwardZ = Math.cos(yaw);
        double rightX =  Math.cos(yaw);
        double rightZ = -Math.sin(yaw);

        double moveX = 0, moveZ = 0;
        if (keysDown.contains(KeyEvent.VK_W)) { moveX += forwardX; moveZ += forwardZ; }
        if (keysDown.contains(KeyEvent.VK_S)) { moveX -= forwardX; moveZ -= forwardZ; }
        if (keysDown.contains(KeyEvent.VK_D)) { moveX += rightX; moveZ += rightZ; }
        if (keysDown.contains(KeyEvent.VK_A)) { moveX -= rightX; moveZ -= rightZ; }

        if (keysDown.contains(KeyEvent.VK_SPACE))   camY = Math.min(camY + MOVE_SPEED * dt, ROOM_HEIGHT - 0.3);
        if (keysDown.contains(KeyEvent.VK_CONTROL)) camY = Math.max(camY - MOVE_SPEED * dt, 0.3);

        double len = Math.hypot(moveX, moveZ);
        if (len > 0.0001) {
            moveX = moveX / len * MOVE_SPEED * dt;
            moveZ = moveZ / len * MOVE_SPEED * dt;
            camX = clamp(camX + moveX, 0.4, ROOM_WIDTH - 0.4);
            camZ = clamp(camZ + moveZ, 0.4, ROOM_DEPTH - 0.6);
        }
    }


    void fireLaser(boolean flagMode) {
        if (gameOver) return;

        double fx =  Math.cos(pitch) * Math.sin(yaw);
        double fy =  Math.sin(pitch);
        double fz =  Math.cos(pitch) * Math.cos(yaw);

        if (fz <= 0.0001) {
            message = "You're not facing the wall!";
            return;
        }

        double t = (WALL_Z - camZ) / fz;
        if (t <= 0) {
            message = "You're not facing the wall!";
            return;
        }

        double hitX = camX + fx * t;
        double hitY = camY + fy * t;

        lastHitX = hitX;
        lastHitY = hitY;
        laserFlashUntil = System.currentTimeMillis() + 150;

        int col = (int) Math.floor((hitX - WALL_LEFT)   / CELL_SIZE);
        int row = (int) Math.floor((BOARD_H - (hitY - WALL_BOTTOM)) / CELL_SIZE);

        if (row < 0 || row >= ROWS || col < 0 || col >= COLS) {
            lastHitOnWall = false;
            message = "Missed the board!";
            return;
        }
        lastHitOnWall = true;

        if (flagMode) {
            if (!revealed[row][col]) {
                flagged[row][col] = !flagged[row][col];
            }
            return;
        }

        if (flagged[row][col] || revealed[row][col]) return;

        if (!minesPlaced) {
            placeMines(row, col);
            minesPlaced = true;
        }

        revealCell(row, col);

        if (mine[row][col]) {
            gameOver = true;
            win = false;
            message = "BOOM! You hit a mine. Press R to play again.";
            for (int r = 0; r < ROWS; r++)
                for (int c = 0; c < COLS; c++)
                    if (mine[r][c]) revealed[r][c] = true;
            triggerExplosion();
            if (!muted) playBoom();
        } else {
            checkWin();
        }
    }

    void placeMines(int safeRow, int safeCol) {
        Random rnd = new Random();
        int placed = 0;
        while (placed < MINES) {
            int r = rnd.nextInt(ROWS);
            int c = rnd.nextInt(COLS);
            if (mine[r][c]) continue;
            if (Math.abs(r - safeRow) <= 1 && Math.abs(c - safeCol) <= 1) continue;
            mine[r][c] = true;
            placed++;
        }
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                int count = 0;
                for (int dr = -1; dr <= 1; dr++) {
                    for (int dc = -1; dc <= 1; dc++) {
                        if (dr == 0 && dc == 0) continue;
                        int nr = r + dr, nc = c + dc;
                        if (nr >= 0 && nr < ROWS && nc >= 0 && nc < COLS && mine[nr][nc]) count++;
                    }
                }
                adjacent[r][c] = count;
            }
        }
    }

    void revealCell(int row, int col) {
        if (row < 0 || row >= ROWS || col < 0 || col >= COLS) return;
        if (revealed[row][col] || flagged[row][col]) return;
        revealed[row][col] = true;
        if (!mine[row][col] && adjacent[row][col] == 0) {
            for (int dr = -1; dr <= 1; dr++) {
                for (int dc = -1; dc <= 1; dc++) {
                    if (dr == 0 && dc == 0) continue;
                    revealCell(row + dr, col + dc);
                }
            }
        }
    }

    void checkWin() {
        int totalSafe = ROWS * COLS - MINES;
        int revealedSafe = 0;
        int flaggedMines = 0;
        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++) {
                if (revealed[r][c] && !mine[r][c]) revealedSafe++;
                if (flagged[r][c] && mine[r][c]) flaggedMines++;
            }
        if (revealedSafe == totalSafe && flaggedMines == MINES) {
            gameOver = true;
            win = true;
            message = "You cleared the field! Press R to play again.";
        } else if (revealedSafe == totalSafe) {
            message = "Flag all remaining mines to win!";
        }
    }

    void triggerExplosion() {
        explosionStartMs = System.currentTimeMillis();
        int N = 120;
        particles = new float[N][];
        for (int i = 0; i < N; i++) {
            float angle = (float)(explRng.nextDouble() * Math.PI * 2);
            float speed = 1.5f + explRng.nextFloat() * 5f;
            float r = explRng.nextFloat() < 0.5f ? 255 : 220 + explRng.nextInt(36);
            float g = (float)(explRng.nextFloat() * 140);
            float b = 0;
            particles[i] = new float[]{
                500, 350,                        
                (float)Math.cos(angle) * speed,  
                (float)Math.sin(angle) * speed,  
                1.0f,                            
                r, g, b
            };
        }
    }

    void updateParticles(float dt) {
        if (explosionStartMs < 0) return;
        for (float[] p : particles) {
            p[0] += p[2];
            p[1] += p[3];
            p[3] += 0.18f; 
            p[4] = Math.max(0, p[4] - dt * 0.9f);
        }
    }

    void drawExplosion(Graphics2D g, int w, int h) {
        if (explosionStartMs < 0) return;
        long elapsed = System.currentTimeMillis() - explosionStartMs;
        if (elapsed > EXPLOSION_DURATION_MS) { explosionStartMs = -1; return; }

        float progress = (float) elapsed / EXPLOSION_DURATION_MS;

        int flashAlpha = (int)(Math.max(0, 1 - progress * 3) * 220);
        if (flashAlpha > 0) {
            g.setColor(new Color(255, 160, 30, flashAlpha));
            g.fillRect(0, 0, w, h);
        }

        float vigStrength = Math.max(0, 1 - progress * 2);
        if (vigStrength > 0) {
            RadialGradientPaint vig = new RadialGradientPaint(
                    new Point2D.Float(w / 2f, h / 2f),
                    Math.max(w, h) * 0.7f,
                    new float[]{0.3f, 1f},
                    new Color[]{new Color(0,0,0,0), new Color(200, 10, 10, (int)(vigStrength * 210))}
            );
            g.setPaint(vig);
            g.fillRect(0, 0, w, h);
        }


        Composite old = g.getComposite();
        for (float[] p : particles) {
            if (p[4] <= 0) continue;
            int alpha = (int)(p[4] * 255);
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, p[4]));
            g.setColor(new Color((int)p[5], (int)p[6], (int)p[7]));
            int sz = (int)(p[4] * 8) + 2;
            g.fillOval((int)p[0] - sz/2, (int)p[1] - sz/2, sz, sz);
        }
        g.setComposite(old);

        if (progress < 0.55f) {
            float scale = (float)Math.min(1.0, progress * 5);
            int fontSize = (int)(scale * 96);
            if (fontSize > 10) {
                Font f = g.getFont().deriveFont(Font.BOLD, fontSize);
                g.setFont(f);
                String boom = "BOOM!";
                FontMetrics fm = g.getFontMetrics();
                int tx = (w - fm.stringWidth(boom)) / 2;
                int ty = h / 2 + fm.getAscent() / 3;
                g.setColor(new Color(0, 0, 0, 120));
                g.drawString(boom, tx + 4, ty + 4);
                g.setColor(new Color(255, 220, 30));
                g.drawString(boom, tx, ty);
            }
        }
    }


    static void toggleFullscreen(JFrame frame) {
        GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        if (gd.getFullScreenWindow() == frame) {
            gd.setFullScreenWindow(null);
            frame.dispose();
            frame.setUndecorated(false);
            frame.setVisible(true);
        } else {
            frame.dispose();
            frame.setUndecorated(true);
            frame.setVisible(true);
            gd.setFullScreenWindow(frame);
        }
    }


    void playBoom() {
        final float vol = volume;
        new Thread(() -> {
            try {
                float sampleRate = 44100f;
                int durationMs = 1400;
                int samples = (int)(sampleRate * durationMs / 1000);
                byte[] buf = new byte[samples];
                Random rng = new Random();

                for (int i = 0; i < samples; i++) {
                    double t = i / sampleRate;
                    double freq = 80 - 60 * (t / (durationMs / 1000.0));
                    double rumble = Math.sin(2 * Math.PI * freq * t);
                    double noise = rng.nextGaussian();
                    double noiseEnv = Math.exp(-t * 6);
                    double rumbleEnv = Math.exp(-t * 1.5);
                    double sample = (noise * noiseEnv * 1.2 + rumble * rumbleEnv * 0.6);
                    sample = Math.max(-1, Math.min(1, sample)) * vol;
                    buf[i] = (byte)(sample * 120);
                }

                AudioFormat fmt = new AudioFormat(sampleRate, 8, 1, true, false);
                DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
                if (!AudioSystem.isLineSupported(info)) return;
                SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info);
                line.open(fmt, 4096);
                line.start();
                line.write(buf, 0, buf.length);
                line.drain();
                line.close();
            } catch (Exception ignored) {}
        }, "boom-sound").start();
    }


    double[] toCameraSpace(double x, double y, double z) {
        double dx = x - camX, dy = y - camY, dz = z - camZ;

        double cY = Math.cos(yaw), sY = Math.sin(yaw);
        double x1 = dx * cY - dz * sY;   
        double z1 = dx * sY + dz * cY;   
        double y1 = dy;


        double cP = Math.cos(pitch), sP = Math.sin(pitch);
        double cx = x1;
        double cy = y1 * cP - z1 * sP;   
        double cz = y1 * sP + z1 * cP;   

        return new double[]{cx, cy, cz};
    }

    Point2D.Double project(double x, double y, double z, int w, int h) {
        double[] cs = toCameraSpace(x, y, z);
        double cx = cs[0], cy = cs[1], cz = cs[2];
        if (cz < 0.05) cz = 0.05; 
        double sx = w / 2.0 + (cx / cz) * FOV_SCALE;
        double sy = h / 2.0 - (cy / cz) * FOV_SCALE;
        return new Point2D.Double(sx, sy);
    }

    boolean inFront(double x, double y, double z) {
        return toCameraSpace(x, y, z)[2] > 0.05;
    }

    static final double NEAR = 0.08;

    List<double[]> clipNear(List<double[]> poly) {
        List<double[]> out = new ArrayList<>();
        int n = poly.size();
        if (n == 0) return out;
        for (int i = 0; i < n; i++) {
            double[] cur = poly.get(i);
            double[] prev = poly.get((i - 1 + n) % n);
            boolean curIn = cur[2] >= NEAR;
            boolean prevIn = prev[2] >= NEAR;
            if (curIn != prevIn) {
                double t = (NEAR - prev[2]) / (cur[2] - prev[2]);
                out.add(new double[]{
                        prev[0] + t * (cur[0] - prev[0]),
                        prev[1] + t * (cur[1] - prev[1]),
                        NEAR
                });
            }
            if (curIn) {
                out.add(cur);
            }
        }
        return out;
    }

    Point2D.Double projectCam(double[] cs, int w, int h) {
        double cz = Math.max(cs[2], NEAR);
        double sx = w / 2.0 + (cs[0] / cz) * FOV_SCALE;
        double sy = h / 2.0 - (cs[1] / cz) * FOV_SCALE;
        return new Point2D.Double(sx, sy);
    }


    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0;
        int W = getWidth(), H = getHeight();

        if (W != fbW || H != fbH) {
            fbW = W; fbH = H;
            framebuffer = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
            fbPixels = ((DataBufferInt) framebuffer.getRaster().getDataBuffer()).getData();
            zbuffer  = new float[W * H];
        }

        Arrays.fill(fbPixels, 0x14181E);
        Arrays.fill(zbuffer,  Float.MAX_VALUE);


        double[] LIGHT = normalize3(new double[]{0.0, 0.7, -0.7});

        List<Quad> quads = new ArrayList<>();
        buildRoomQuads(quads);
        buildMinefieldQuads(quads);

        List<double[]> cellLabels = new ArrayList<>();

        for (Quad q : quads) {

            double[] e1 = sub3(q.pts[1], q.pts[0]);
            double[] e2 = sub3(q.pts[2], q.pts[0]);
            double[] normal = normalize3(cross3(e1, e2));

            double[] faceCentre = {
                (q.pts[0][0]+q.pts[1][0]+q.pts[2][0])/3.0,
                (q.pts[0][1]+q.pts[1][1]+q.pts[2][1])/3.0,
                (q.pts[0][2]+q.pts[1][2]+q.pts[2][2])/3.0
            };
            double[] toEye = sub3(new double[]{camX,camY,camZ}, faceCentre);
            if (dot3(normal, toEye) < 0) { normal[0]=-normal[0]; normal[1]=-normal[1]; normal[2]=-normal[2]; }

            double diffuse   = Math.max(0, dot3(normal, LIGHT));
            double brightness = 0.28 + diffuse * 0.72;
            int litRGB = shade(q.color.getRGB(), brightness);

            double[][] cv = new double[q.pts.length][];
            for (int i = 0; i < q.pts.length; i++)
                cv[i] = toCameraSpace(q.pts[i][0], q.pts[i][1], q.pts[i][2]);

            int[][] triIdx = {{0,1,2},{0,2,3}};
            for (int[] ti : triIdx) {
                List<double[]> tri = Arrays.asList(cv[ti[0]], cv[ti[1]], cv[ti[2]]);
                List<double[]> clipped = clipNear(tri);
                if (clipped.size() < 3) continue;
                for (int i = 1; i < clipped.size()-1; i++)
                    rasterizeTri(clipped.get(0), clipped.get(i), clipped.get(i+1),
                                 litRGB, W, H);
            }

            if (q.userRow >= 0) {
                double[] cc = toCameraSpace(
                    (q.pts[0][0]+q.pts[2][0])/2.0,
                    (q.pts[0][1]+q.pts[2][1])/2.0,
                    (q.pts[0][2]+q.pts[2][2])/2.0);
                if (cc[2] > NEAR)
                    cellLabels.add(new double[]{
                        W/2.0 + cc[0]/cc[2]*FOV_SCALE,
                        H/2.0 - cc[1]/cc[2]*FOV_SCALE,
                        cc[2], q.userRow, q.userCol});
            }
        }

        g.drawImage(framebuffer, 0, 0, null);

        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        drawCellLabels(g, cellLabels, W, H);
        drawExplosion(g, W, H);
        drawCrosshairAndHud(g, W, H);
    }

    static class Quad {
        double[][] pts;  
        Color color;
        int userRow = -1, userCol = -1;
        Quad(double[][] pts, Color color) { this.pts = pts; this.color = color; }
    }

    void rasterizeTri(double[] c0, double[] c1, double[] c2, int rgb, int W, int H) {

        double iz0 = 1.0/c0[2], iz1 = 1.0/c1[2], iz2 = 1.0/c2[2];
        double half_w = W * 0.5, half_h = H * 0.5;
        double px0 = half_w + c0[0]*iz0*FOV_SCALE, py0 = half_h - c0[1]*iz0*FOV_SCALE;
        double px1 = half_w + c1[0]*iz1*FOV_SCALE, py1 = half_h - c1[1]*iz1*FOV_SCALE;
        double px2 = half_w + c2[0]*iz2*FOV_SCALE, py2 = half_h - c2[1]*iz2*FOV_SCALE;


        int minX = Math.max(0,   (int) Math.min(px0, Math.min(px1, px2)));
        int maxX = Math.min(W-1, (int) Math.ceil(Math.max(px0, Math.max(px1, px2))));
        int minY = Math.max(0,   (int) Math.min(py0, Math.min(py1, py2)));
        int maxY = Math.min(H-1, (int) Math.ceil(Math.max(py0, Math.max(py1, py2))));
        if (minX > maxX || minY > maxY) return;


        double denom = (py1-py2)*(px0-px2) + (px2-px1)*(py0-py2);
        if (Math.abs(denom) < 0.5) return;
        double invDenom = 1.0 / denom;

        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {

                double w0 = ((py1-py2)*(x-px2) + (px2-px1)*(y-py2)) * invDenom;
                double w1 = ((py2-py0)*(x-px2) + (px0-px2)*(y-py2)) * invDenom;
                double w2 = 1.0 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) continue;

                float depth = (float)(1.0 / (w0*iz0 + w1*iz1 + w2*iz2));
                int idx = y * W + x;
                if (depth < zbuffer[idx]) {
                    zbuffer[idx] = depth;
                    fbPixels[idx] = rgb;
                }
            }
        }
    }


    void drawCellLabels(Graphics2D g, List<double[]> labels, int W, int H) {
        for (double[] lb : labels) {
            int row = (int) lb[3], col = (int) lb[4];
            String label = null;
            Color textColor = Color.BLACK;
            if (revealed[row][col]) {
                if (mine[row][col]) { label = "\u2737"; textColor = new Color(40,0,0); }
                else if (adjacent[row][col] > 0) {
                    label = String.valueOf(adjacent[row][col]);
                    Color[] nc = {null,
                        new Color(30,60,200), new Color(20,120,40), new Color(200,30,30),
                        new Color(90,10,130), new Color(130,40,10), new Color(20,130,130),
                        new Color(10,10,10),  new Color(90,90,90)};
                    textColor = nc[Math.min(adjacent[row][col], 8)];
                }
            } else if (flagged[row][col]) { label = "\u2691"; textColor = new Color(180,20,20); }

            if (label == null) continue;
            double camZ = lb[2];
            float size = (float) Math.max(8, Math.min(42, FOV_SCALE / camZ * CELL_SIZE * 0.55));
            g.setFont(g.getFont().deriveFont(Font.BOLD, size));
            FontMetrics fm = g.getFontMetrics();
            int tx = (int)(lb[0] - fm.stringWidth(label)/2.0);
            int ty = (int)(lb[1] + fm.getAscent()*0.38);
            g.setColor(new Color(0,0,0,100));
            g.drawString(label, tx+1, ty+1);
            g.setColor(textColor);
            g.drawString(label, tx, ty);
        }
    }


    static double[] sub3(double[] a, double[] b) {
        return new double[]{a[0]-b[0], a[1]-b[1], a[2]-b[2]};
    }
    static double[] cross3(double[] a, double[] b) {
        return new double[]{a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]};
    }
    static double dot3(double[] a, double[] b) { return a[0]*b[0]+a[1]*b[1]+a[2]*b[2]; }
    static double[] normalize3(double[] v) {
        double len = Math.sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2]);
        return len < 1e-9 ? new double[]{0,0,1} : new double[]{v[0]/len,v[1]/len,v[2]/len};
    }
    static int shade(int rgb, double brightness) {
        brightness = Math.max(0, Math.min(1, brightness));
        int r = (int)(((rgb>>16)&0xFF) * brightness);
        int gr= (int)(((rgb>>8 )&0xFF) * brightness);
        int b = (int)(( rgb     &0xFF) * brightness);
        return (r<<16)|(gr<<8)|b;
    }

    void buildRoomQuads(List<Quad> quads) {
        Color floorColor = new Color(60, 55, 50);
        Color ceilColor = new Color(40, 42, 50);
        Color wallColor = new Color(70, 75, 90);
        Color frameColor = new Color(90, 60, 40);

        quads.add(makeQuad(new double[][]{
                {0, 0, 0}, {ROOM_WIDTH, 0, 0}, {ROOM_WIDTH, 0, ROOM_DEPTH}, {0, 0, ROOM_DEPTH}
        }, floorColor));

        quads.add(makeQuad(new double[][]{
                {0, ROOM_HEIGHT, 0}, {0, ROOM_HEIGHT, ROOM_DEPTH}, {ROOM_WIDTH, ROOM_HEIGHT, ROOM_DEPTH}, {ROOM_WIDTH, ROOM_HEIGHT, 0}
        }, ceilColor));

        quads.add(makeQuad(new double[][]{
                {0, 0, 0}, {0, 0, ROOM_DEPTH}, {0, ROOM_HEIGHT, ROOM_DEPTH}, {0, ROOM_HEIGHT, 0}
        }, wallColor));

        quads.add(makeQuad(new double[][]{
                {ROOM_WIDTH, 0, 0}, {ROOM_WIDTH, ROOM_HEIGHT, 0}, {ROOM_WIDTH, ROOM_HEIGHT, ROOM_DEPTH}, {ROOM_WIDTH, 0, ROOM_DEPTH}
        }, wallColor));

        quads.add(makeQuad(new double[][]{
                {0, 0, 0}, {0, ROOM_HEIGHT, 0}, {ROOM_WIDTH, ROOM_HEIGHT, 0}, {ROOM_WIDTH, 0, 0}
        }, wallColor));

        quads.add(makeQuad(new double[][]{
                {0, 0, WALL_Z}, {ROOM_WIDTH, 0, WALL_Z}, {ROOM_WIDTH, ROOM_HEIGHT, WALL_Z}, {0, ROOM_HEIGHT, WALL_Z}
        }, frameColor));
    }

    Quad makeQuad(double[][] pts, Color color) { return new Quad(pts, color); }

    void buildMinefieldQuads(List<Quad> quads) {
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                double x0 = WALL_LEFT + c * CELL_SIZE;
                double x1 = x0 + CELL_SIZE;
                double y1 = WALL_BOTTOM + (ROWS - r) * CELL_SIZE;
                double y0 = y1 - CELL_SIZE;
                double inset = CELL_SIZE * 0.04;
                double z = WALL_Z - 0.15;

                Quad q = makeQuad(new double[][]{
                        {x0+inset, y0+inset, z}, {x1-inset, y0+inset, z},
                        {x1-inset, y1-inset, z}, {x0+inset, y1-inset, z}
                }, cellColor(r, c));
                q.userRow = r;
                q.userCol = c;
                quads.add(q);
            }
        }
    }

    Color cellColor(int r, int c) {
        if (revealed[r][c]) {
            if (mine[r][c]) return new Color(200, 40, 40);
            int n = adjacent[r][c];
            if (n == 0) return new Color(225, 225, 225);
            Color[] numColors = {
                    null,
                    new Color(60, 90, 230), new Color(40, 140, 60), new Color(220, 50, 50),
                    new Color(100, 30, 150), new Color(150, 60, 20), new Color(40, 150, 150),
                    new Color(20, 20, 20), new Color(120, 120, 120)
            };
            return numColors[Math.min(n, 8)] != null ? blend(numColors[Math.min(n, 8)], Color.WHITE, 0.6) : Color.WHITE;
        }
        if (flagged[r][c]) return new Color(230, 170, 30);
        return ((r + c) % 2 == 0) ? new Color(150, 155, 165) : new Color(125, 130, 140);
    }

    static Color blend(Color a, Color b, double t) {
        int r = (int) (a.getRed() * t + b.getRed() * (1 - t));
        int g = (int) (a.getGreen() * t + b.getGreen() * (1 - t));
        int bl = (int) (a.getBlue() * t + b.getBlue() * (1 - t));
        return new Color(r, g, bl);
    }

    void drawCrosshairAndHud(Graphics2D g, int w, int h) {
        int cx = w / 2, cy = h / 2;
        g.setStroke(new BasicStroke(2));
        g.setColor(new Color(0, 0, 0, 120));
        g.drawLine(cx - 11, cy, cx + 11, cy);
        g.drawLine(cx, cy - 11, cx, cy + 11);
        g.setColor(new Color(255, 60, 60, 230));
        g.drawLine(cx - 10, cy, cx + 10, cy);
        g.drawLine(cx, cy - 10, cx, cy + 10);

        if (System.currentTimeMillis() < laserFlashUntil) {
            g.setColor(new Color(255, 80, 80, 160));
            g.setStroke(new BasicStroke(2.5f));
            g.drawLine(w - 40, h - 20, cx, cy);
            g.fillOval(cx - 6, cy - 6, 12, 12);
        }

        int minesLeft = MINES;
        int flagCount = 0;
        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++)
                if (flagged[r][c]) { flagCount++; minesLeft--; }

        int panelW = 160, panelH = 68, panelX = w - panelW - 12, panelY = 10;
        g.setColor(new Color(10, 10, 20, 185));
        g.fillRoundRect(panelX, panelY, panelW, panelH, 12, 12);
        g.setColor(new Color(255, 255, 255, 40));
        g.setStroke(new BasicStroke(1));
        g.drawRoundRect(panelX, panelY, panelW, panelH, 12, 12);

        g.setFont(g.getFont().deriveFont(Font.PLAIN, 13f));
        g.setColor(new Color(200, 200, 210));
        g.drawString("💣  Mines left", panelX + 12, panelY + 19);
        g.setFont(g.getFont().deriveFont(Font.BOLD, 22f));
        g.setColor(minesLeft <= 0 ? new Color(80, 220, 100) : new Color(255, 100, 100));
        g.drawString(String.valueOf(minesLeft), panelX + 12, panelY + 44);

        g.setFont(g.getFont().deriveFont(Font.PLAIN, 13f));
        g.setColor(new Color(200, 200, 210));
        g.drawString("🚩  Flags", panelX + 90, panelY + 19);
        g.setFont(g.getFont().deriveFont(Font.BOLD, 22f));
        g.setColor(new Color(255, 200, 60));
        g.drawString(String.valueOf(flagCount), panelX + 90, panelY + 44);

        int muteX = w - 48, muteY = 88, muteW = 36, muteH = 24;
        g.setColor(new Color(10, 10, 20, 185));
        g.fillRoundRect(muteX, muteY, muteW, muteH, 8, 8);
        g.setColor(new Color(255, 255, 255, 40));
        g.setStroke(new BasicStroke(1));
        g.drawRoundRect(muteX, muteY, muteW, muteH, 8, 8);
        g.setFont(g.getFont().deriveFont(Font.BOLD, 11f));
        g.setColor(muted ? new Color(255, 90, 90) : new Color(100, 220, 100));
        String muteLabel = muted ? "🔇" : "🔊";
        FontMetrics muteF = g.getFontMetrics();
        g.drawString(muteLabel, muteX + (muteW - muteF.stringWidth(muteLabel)) / 2, muteY + 16);

        g.setFont(g.getFont().deriveFont(Font.PLAIN, 12f));
        g.setColor(new Color(180, 180, 180, 200));
        String hint = "WASD move  |  Space/Ctrl up/down  |  Mouse look  |  LClick reveal  |  RClick flag  |  R restart  |  U mute  |  F fullscreen  |  M menu";
        g.drawString(hint, 10, h - 22);
        g.setColor(new Color(140, 200, 255, 200));
        String volPct = muted ? "MUTED" : "Vol " + Math.round(volume * 100) + "%";
        g.drawString("Difficulty: " + difficulty.label + "  (" + ROWS + "×" + COLS + ", " + MINES + " mines)   " + volPct, 10, h - 6);

        g.setFont(g.getFont().deriveFont(Font.BOLD, 18f));
        FontMetrics fm = g.getFontMetrics();
        String msg = message;
        g.setColor(new Color(0, 0, 0, 120));
        g.drawString(msg, (w - fm.stringWidth(msg)) / 2 + 2, 36 + 2);
        g.setColor(gameOver ? (win ? new Color(80, 220, 100) : new Color(255, 80, 80)) : new Color(255, 230, 60));
        g.drawString(msg, (w - fm.stringWidth(msg)) / 2, 36);

        if (!mouseControlActive) {
            g.setColor(new Color(0, 0, 0, 160));
            g.fillRect(0, 0, w, h);
            g.setColor(Color.WHITE);
            g.setFont(g.getFont().deriveFont(Font.BOLD, 24f));
            String msg2 = "Click to resume mouse look  (ESC to toggle)";
            FontMetrics fm2 = g.getFontMetrics();
            g.drawString(msg2, (w - fm2.stringWidth(msg2)) / 2, h / 2);
        }
    }

    public static void main(String[] args) {
        JFrame frame = new JFrame("Minesweeper 3D - Laser Edition");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        CardLayout cards = new CardLayout();
        JPanel root = new JPanel(cards);
        Minesweeper3D[] currentGame = new Minesweeper3D[1];
        float[] sharedVolume = {0.8f};
        boolean[] sharedMuted = {false};
        JPanel[] menuHolder = new JPanel[1];

        menuHolder[0] = buildMenuPanel(frame, sharedVolume, sharedMuted, diff ->
                startGame(diff, frame, root, cards, currentGame, sharedVolume, sharedMuted, menuHolder));
        root.add(menuHolder[0], "menu");
        cards.show(root, "menu");

        frame.add(root);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    static void startGame(Difficulty diff, JFrame frame, JPanel root, CardLayout cards,
                          Minesweeper3D[] currentGame,
                          float[] sharedVolume, boolean[] sharedMuted,
                          JPanel[] menuHolder) {
        if (currentGame[0] != null) {
            currentGame[0].timer.stop();
            root.remove(currentGame[0]);
        }
        Minesweeper3D game = new Minesweeper3D(diff);
        game.parentFrame = frame;
        game.volume = sharedVolume[0];
        game.muted  = sharedMuted[0];
        currentGame[0] = game;
        game.onBackToMenu = () -> {
            sharedVolume[0] = game.volume;
            sharedMuted[0]  = game.muted;
            game.timer.stop();
            root.remove(menuHolder[0]);
            menuHolder[0] = buildMenuPanel(frame, sharedVolume, sharedMuted, d ->
                    startGame(d, frame, root, cards, currentGame, sharedVolume, sharedMuted, menuHolder));
            root.add(menuHolder[0], "menu");
            cards.show(root, "menu");
            frame.requestFocusInWindow();
        };
        root.add(game, "game");
        cards.show(root, "game");
        SwingUtilities.invokeLater(game::requestFocusInWindow);
    }

    interface DifficultyChoice { void chosen(Difficulty d); }

    static JPanel buildMenuPanel(JFrame frame, float[] sharedVolume, boolean[] sharedMuted,
                                 DifficultyChoice callback) {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setPreferredSize(new Dimension(1000, 700));
        panel.setBackground(new Color(20, 24, 34));

        JPanel inner = new JPanel();
        inner.setOpaque(false);
        inner.setLayout(new BoxLayout(inner, BoxLayout.Y_AXIS));

        JLabel title = new JLabel("MINESWEEPER 3D");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 42f));
        title.setForeground(Color.WHITE);
        title.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel subtitle = new JLabel("Choose your difficulty");
        subtitle.setFont(subtitle.getFont().deriveFont(Font.PLAIN, 18f));
        subtitle.setForeground(new Color(200, 200, 210));
        subtitle.setAlignmentX(Component.CENTER_ALIGNMENT);

        inner.add(title);
        inner.add(Box.createVerticalStrut(8));
        inner.add(subtitle);
        inner.add(Box.createVerticalStrut(24));

        for (Difficulty d : Difficulty.values()) {
            JButton btn = new JButton(String.format("%-8s  %dx%d board, %d mines",
                    d.label, d.rows, d.cols, d.mines));
            btn.setAlignmentX(Component.CENTER_ALIGNMENT);
            btn.setFont(btn.getFont().deriveFont(Font.PLAIN, 18f));
            btn.setMaximumSize(new Dimension(380, 44));
            btn.setFocusPainted(false);
            btn.addActionListener(e -> callback.chosen(d));
            inner.add(btn);
            inner.add(Box.createVerticalStrut(10));
        }

        inner.add(Box.createVerticalStrut(20));

        JSeparator sep = new JSeparator();
        sep.setMaximumSize(new Dimension(380, 2));
        sep.setForeground(new Color(80, 85, 100));
        inner.add(sep);
        inner.add(Box.createVerticalStrut(16));

        JLabel volTitle = new JLabel("Volume");
        volTitle.setFont(volTitle.getFont().deriveFont(Font.BOLD, 14f));
        volTitle.setForeground(new Color(200, 200, 210));
        volTitle.setAlignmentX(Component.CENTER_ALIGNMENT);

        JSlider volSlider = new JSlider(0, 100, Math.round(sharedVolume[0] * 100));
        volSlider.setOpaque(false);
        volSlider.setForeground(new Color(180, 200, 255));
        volSlider.setMaximumSize(new Dimension(340, 40));
        volSlider.setAlignmentX(Component.CENTER_ALIGNMENT);
        volSlider.setPaintTicks(true);
        volSlider.setMajorTickSpacing(25);
        volSlider.setMinorTickSpacing(5);

        JLabel volPctLabel = new JLabel(Math.round(sharedVolume[0] * 100) + "%");
        volPctLabel.setFont(volPctLabel.getFont().deriveFont(Font.PLAIN, 13f));
        volPctLabel.setForeground(new Color(160, 200, 255));
        volPctLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

        volSlider.addChangeListener(e -> {
            float v = volSlider.getValue() / 100f;
            sharedVolume[0] = v;
            volPctLabel.setText(volSlider.getValue() + "%");
        });

        inner.add(volTitle);
        inner.add(Box.createVerticalStrut(4));
        inner.add(volSlider);
        inner.add(volPctLabel);
        inner.add(Box.createVerticalStrut(12));

        JCheckBox muteBox = new JCheckBox("Mute sound", sharedMuted[0]);
        muteBox.setOpaque(false);
        muteBox.setForeground(new Color(200, 200, 210));
        muteBox.setFont(muteBox.getFont().deriveFont(Font.PLAIN, 14f));
        muteBox.setAlignmentX(Component.CENTER_ALIGNMENT);
        muteBox.setFocusPainted(false);
        muteBox.addActionListener(e -> sharedMuted[0] = muteBox.isSelected());
        inner.add(muteBox);
        inner.add(Box.createVerticalStrut(10));

        JButton fsBtn = new JButton(isFullscreen(frame) ? "Exit Fullscreen  [F]" : "Enter Fullscreen  [F]");
        fsBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
        fsBtn.setFont(fsBtn.getFont().deriveFont(Font.PLAIN, 14f));
        fsBtn.setMaximumSize(new Dimension(260, 36));
        fsBtn.setFocusPainted(false);
        fsBtn.addActionListener(e -> {
            toggleFullscreen(frame);
            fsBtn.setText(isFullscreen(frame) ? "Exit Fullscreen  [F]" : "Enter Fullscreen  [F]");
        });
        inner.add(fsBtn);
        inner.add(Box.createVerticalStrut(16));

        JLabel hint = new JLabel("Press M in-game to return here  •  F toggles fullscreen");
        hint.setFont(hint.getFont().deriveFont(Font.ITALIC, 12f));
        hint.setForeground(new Color(130, 130, 145));
        hint.setAlignmentX(Component.CENTER_ALIGNMENT);
        inner.add(hint);

        panel.add(inner);
        return panel;
    }

    static boolean isFullscreen(JFrame frame) {
        GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        return gd.getFullScreenWindow() == frame;
    }
}
