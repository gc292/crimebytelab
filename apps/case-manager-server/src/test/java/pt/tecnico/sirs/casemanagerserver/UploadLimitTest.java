package pt.tecnico.sirs.casemanagerserver;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.servlet.ServletException;
import java.util.concurrent.CompletionException;
import org.eclipse.jetty.http.BadMessageException;
import org.junit.jupiter.api.Test;

class UploadLimitTest {

    @Test
    void recognizesTheWrappedJettyFileSizeFailure() {
        var failure = new ServletException(
            new BadMessageException(
                400,
                "bad multipart",
                new CompletionException(
                    new IllegalStateException("max file size exceeded: 1048576")
                )
            )
        );
        assertTrue(Cases.oversizedMultipart(failure));
    }

    @Test
    void recognizesTheTotalMultipartRequestLimit() {
        assertTrue(
            Cases.oversizedMultipart(
                new ServletException(
                    new IllegalStateException("max length exceeded: 2097152")
                )
            )
        );
    }

    @Test
    void malformedMultipartAndUnrelatedServletFailuresAreNotSizeFailures() {
        assertFalse(
            Cases.oversizedMultipart(
                new ServletException(new BadMessageException(400, "bad multipart"))
            )
        );
        assertFalse(
            Cases.oversizedMultipart(
                new ServletException(new IllegalStateException("another failure"))
            )
        );
        assertFalse(
            Cases.oversizedMultipart(
                new ServletException(new IllegalStateException())
            )
        );
    }

    @Test
    void doesNotTranslateAnUnrelatedApplicationException() {
        assertFalse(
            Cases.oversizedMultipart(
                new IllegalStateException("max file size exceeded: 1048576")
            )
        );
    }
}
