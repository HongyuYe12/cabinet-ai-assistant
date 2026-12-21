import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/** Creates reviewable pseudo-labels from real floorplan screenshots. */
public class RealFloorplanPseudoLabeler {
    private static final int SIZE = 768;
    private static final Color[] COLORS = {
            new Color(250,250,250), new Color(30,41,59), new Color(245,158,11),
            new Color(14,165,233), new Color(187,247,208)
    };

    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("Usage: output-dir image1 [image2 ...]");
        Path root = Path.of(args[0]);
        List<String> rows = new ArrayList<>();
        rows.add("id,source_file,wall_pixels,door_candidates,window_candidates,room_regions,status");
        for (int i = 1; i < args.length; i++) {
            BufferedImage original = ImageIO.read(Path.of(args[i]).toFile());
            if (original == null) throw new IOException("Cannot read " + args[i]);
            Result result = process(original);
            String id = String.format("real_%04d", i);
            write(root.resolve("images").resolve(id + ".png"), result.image);
            write(root.resolve("masks_pseudo").resolve(id + ".png"), result.mask);
            write(root.resolve("masks_color").resolve(id + ".png"), colorize(result.mask));
            write(root.resolve("overlays").resolve(id + ".png"), result.overlay);
            rows.add(String.join(",", id, quote(Path.of(args[i]).getFileName().toString()),
                    String.valueOf(result.wallPixels), String.valueOf(result.doors),
                    String.valueOf(result.windows), String.valueOf(result.rooms), "needs_manual_review"));
        }
        Files.createDirectories(root);
        Files.write(root.resolve("metadata.csv"), rows, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("classes.json"), "{\"0\":\"background\",\"1\":\"wall\",\"2\":\"door\",\"3\":\"window\",\"4\":\"room\"}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("README.md"), """
                # Real floorplan working set

                These files are automatically generated pseudo-labels and must be manually reviewed.
                Do not treat masks_pseudo as ground truth. Recommended review tool: CVAT or Label Studio.
                The source screenshots are kept local and should not be redistributed without permission.

                Label IDs: 0 background, 1 wall, 2 door candidate, 3 window candidate, 4 room region.
                """, StandardCharsets.UTF_8);
        System.out.println("Processed " + (args.length - 1) + " real floorplans at " + root.toAbsolutePath());
    }

    private static Result process(BufferedImage original) {
        boolean darkBackground = cornerLuminance(original) < 110;
        boolean[][] foreground = foreground(original, darkBackground);
        Component main = largestComponent(dilate(foreground, 2));
        int pad = 30;
        int x0 = Math.max(0, main.minX - pad), y0 = Math.max(0, main.minY - pad);
        int x1 = Math.min(original.getWidth(), main.maxX + pad), y1 = Math.min(original.getHeight(), main.maxY + pad);
        BufferedImage crop = original.getSubimage(x0, y0, Math.max(1, x1-x0), Math.max(1, y1-y0));
        BufferedImage image = fit(crop, SIZE, SIZE, darkBackground ? Color.BLACK : Color.WHITE);

        boolean[][] fg = foreground(image, darkBackground);
        boolean[][] walls = new boolean[SIZE][SIZE], thin = new boolean[SIZE][SIZE];
        for(Component c:components(fg,10)){
            if(c.area>700||c.width()>55||c.height()>55)for(int[]p:c.pixels)walls[p[1]][p[0]]=true;
        }
        int wallPixels = 0;
        for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++){
            thin[y][x]=fg[y][x]&&!walls[y][x];
            if(walls[y][x])wallPixels++;
        }
        boolean[][] roomFree = invert(close(walls, 12));
        List<Component> roomComponents = components(roomFree, Math.max(700, SIZE*SIZE/450)).stream()
                .filter(c -> !c.border && c.area < SIZE*SIZE/2).limit(30).toList();
        List<Component> thinComponents = components(thin, 18).stream()
                .filter(c -> !c.border && c.area < 2200 && (c.width()>42 || c.height()>42)).limit(120).toList();

        BufferedImage mask = new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_BYTE_GRAY);
        WritableRaster label = mask.getRaster();
        for(Component room:roomComponents)paintPixels(label,room,4);
        for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++)if(walls[y][x])label.setSample(x,y,0,1);
        int doors=0,windows=0;
        for(Component c:thinComponents){
            boolean edge=c.minX<90||c.maxX>SIZE-90||c.minY<90||c.maxY>SIZE-90;
            int value=edge?3:2;if(edge)windows++;else doors++;
            paintPixels(label,c,value);
        }

        BufferedImage overlay=copy(image);BufferedImage colors=colorize(mask);Graphics2D g=overlay.createGraphics();
        g.setComposite(AlphaComposite.SrcOver.derive(.36f));g.drawImage(colors,0,0,null);g.dispose();
        return new Result(image,mask,overlay,wallPixels,doors,windows,roomComponents.size());
    }

    private static boolean[][] foreground(BufferedImage image, boolean darkBackground){
        int h=image.getHeight(),w=image.getWidth();boolean[][] out=new boolean[h][w];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){int l=lum(image.getRGB(x,y));out[y][x]=darkBackground?l>115:l<175;}return out;
    }
    private static int cornerLuminance(BufferedImage image){int d=12;return (lum(image.getRGB(d,d))+lum(image.getRGB(image.getWidth()-d-1,d))+lum(image.getRGB(d,image.getHeight()-d-1))+lum(image.getRGB(image.getWidth()-d-1,image.getHeight()-d-1)))/4;}
    private static int lum(int rgb){return(int)(.2126*((rgb>>16)&255)+.7152*((rgb>>8)&255)+.0722*(rgb&255));}
    private static int nearby(boolean[][]m,int x,int y,int r){int n=0;for(int yy=Math.max(0,y-r);yy<=Math.min(m.length-1,y+r);yy++)for(int xx=Math.max(0,x-r);xx<=Math.min(m[0].length-1,x+r);xx++)if(m[yy][xx])n++;return n;}
    private static boolean[][] dilate(boolean[][]m,int r){int h=m.length,w=m[0].length;boolean[][]o=new boolean[h][w];for(int y=0;y<h;y++)for(int x=0;x<w;x++)if(m[y][x])for(int yy=Math.max(0,y-r);yy<=Math.min(h-1,y+r);yy++)for(int xx=Math.max(0,x-r);xx<=Math.min(w-1,x+r);xx++)o[yy][xx]=true;return o;}
    private static boolean[][] erode(boolean[][]m,int r){int h=m.length,w=m[0].length;boolean[][]o=new boolean[h][w];for(int y=r;y<h-r;y++)for(int x=r;x<w-r;x++){boolean keep=true;for(int yy=y-r;yy<=y+r&&keep;yy++)for(int xx=x-r;xx<=x+r;xx++)if(!m[yy][xx]){keep=false;break;}o[y][x]=keep;}return o;}
    private static boolean[][] close(boolean[][]m,int r){return erode(dilate(m,r),r);}
    private static boolean[][] invert(boolean[][]m){boolean[][]o=new boolean[m.length][m[0].length];for(int y=0;y<m.length;y++)for(int x=0;x<m[0].length;x++)o[y][x]=!m[y][x];return o;}
    private static Component largestComponent(boolean[][]m){return components(m,20).stream().max((a,b)->Integer.compare(a.area,b.area)).orElse(new Component(0,0,m[0].length,m.length));}
    private static List<Component> components(boolean[][]m,int min){int h=m.length,w=m[0].length;boolean[][]s=new boolean[h][w];List<Component>out=new ArrayList<>();int[]dx={1,-1,0,0,1,1,-1,-1},dy={0,0,1,-1,1,-1,1,-1};for(int sy=0;sy<h;sy++)for(int sx=0;sx<w;sx++){if(!m[sy][sx]||s[sy][sx])continue;Component c=new Component(sx,sy,w,h);ArrayDeque<int[]>q=new ArrayDeque<>();q.add(new int[]{sx,sy});s[sy][sx]=true;while(!q.isEmpty()){int[]p=q.removeFirst();c.add(p[0],p[1],w,h);for(int i=0;i<8;i++){int nx=p[0]+dx[i],ny=p[1]+dy[i];if(nx>=0&&ny>=0&&nx<w&&ny<h&&m[ny][nx]&&!s[ny][nx]){s[ny][nx]=true;q.add(new int[]{nx,ny});}}}if(c.area>=min)out.add(c);}return out;}
    private static BufferedImage fit(BufferedImage src,int w,int h,Color bg){BufferedImage out=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);Graphics2D g=out.createGraphics();g.setColor(bg);g.fillRect(0,0,w,h);double scale=Math.min((w-30)/(double)src.getWidth(),(h-30)/(double)src.getHeight());int nw=(int)(src.getWidth()*scale),nh=(int)(src.getHeight()*scale);g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(src,(w-nw)/2,(h-nh)/2,nw,nh,null);g.dispose();return out;}
    private static BufferedImage copy(BufferedImage src){BufferedImage out=new BufferedImage(src.getWidth(),src.getHeight(),BufferedImage.TYPE_INT_RGB);Graphics2D g=out.createGraphics();g.drawImage(src,0,0,null);g.dispose();return out;}
    private static BufferedImage colorize(BufferedImage mask){BufferedImage out=new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_INT_RGB);WritableRaster r=mask.getRaster();for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++)out.setRGB(x,y,COLORS[Math.min(4,r.getSample(x,y,0))].getRGB());return out;}
    private static void fill(WritableRaster r,int x,int y,int w,int h,int v){for(int yy=Math.max(0,y);yy<Math.min(SIZE,y+h);yy++)for(int xx=Math.max(0,x);xx<Math.min(SIZE,x+w);xx++)r.setSample(xx,yy,0,v);}
    private static void paintPixels(WritableRaster r,Component c,int v){for(int[]p:c.pixels)r.setSample(p[0],p[1],0,v);}
    private static void write(Path path,BufferedImage image)throws IOException{Files.createDirectories(path.getParent());ImageIO.write(image,"png",path.toFile());}
    private static String quote(String s){return '"'+s.replace("\"","\"\"")+'"';}
    private static class Component{int area,minX,minY,maxX,maxY;boolean border;List<int[]>pixels=new ArrayList<>();Component(int x,int y,int w,int h){minX=maxX=x;minY=maxY=y;}void add(int x,int y,int w,int h){area++;pixels.add(new int[]{x,y});minX=Math.min(minX,x);minY=Math.min(minY,y);maxX=Math.max(maxX,x);maxY=Math.max(maxY,y);border|=x==0||y==0||x==w-1||y==h-1;}int width(){return maxX-minX+1;}int height(){return maxY-minY+1;}}
    private record Result(BufferedImage image,BufferedImage mask,BufferedImage overlay,int wallPixels,int doors,int windows,int rooms){}
}
