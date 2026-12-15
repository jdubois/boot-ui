import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.XPathFactory;

/** Filter the developer extension only in disposable CI checkouts and Docker build stages. */
class PrepareMaven {
    public static void main(String[] args) throws Exception {
        var file = Path.of(".mvn/extensions.xml");
        if (Files.notExists(file)) {
            return;
        }

        var factory = DocumentBuilderFactory.newDefaultNSInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var document = factory.newDocumentBuilder().parse(file.toFile());
        var root = document.getDocumentElement();
        var xpath = XPathFactory.newDefaultInstance().newXPath();
        var matches = xpath.evaluateExpression(
                "*[local-name()='extension']"
                        + "[normalize-space(*[local-name()='groupId'])='com.julien-dubois.cacheteria']"
                        + "[normalize-space(*[local-name()='artifactId'])='cacheteria-maven-extension']",
                root,
                javax.xml.xpath.XPathNodes.class);
        if (matches.size() == 0) {
            return;
        }
        for (var extension : matches) {
            root.removeChild(extension);
        }
        if (root.getElementsByTagNameNS("*", "extension").getLength() == 0) {
            Files.delete(file);
        } else {
            TransformerFactory.newDefaultInstance()
                    .newTransformer()
                    .transform(new DOMSource(document), new StreamResult(file.toFile()));
        }
    }
}
