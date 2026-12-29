import org.apache.catalina.startup.Tomcat;

// Run the same WAR deployment on Tomcat 9 and 10. No Icebase classes on this class path.
public class Container {
    public static void main(String[] args) throws Exception {
        Tomcat server = new Tomcat();
        server.setBaseDir(System.getProperty("java.io.tmpdir"));
        server.setPort(Integer.parseInt(args[0]));
        server.getConnector().setProperty("address", "127.0.0.1");
        server.setAddDefaultWebXmlToWebapp(false);
        server.addWebapp("", args[1]);
        server.start();
        server.getServer().await();
    }
}
