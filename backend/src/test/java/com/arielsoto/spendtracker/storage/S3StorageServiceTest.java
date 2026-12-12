package com.arielsoto.spendtracker.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.Resource;
import org.springframework.mock.web.MockMultipartFile;

import io.awspring.cloud.s3.ObjectMetadata;
import io.awspring.cloud.s3.S3Resource;
import io.awspring.cloud.s3.S3Template;

@ExtendWith(MockitoExtension.class)
class S3StorageServiceTest {

    private static final String BUCKET = "test-bucket";

    @Mock
    private S3Template s3Template;

    private S3StorageService storageService;

    @BeforeEach
    void setUp() {
        storageService = new S3StorageService(
            s3Template,
            new S3Properties(BUCKET, Duration.ofSeconds(10))
        );
    }

    @Test
    void storeUploadsTheFileWithTheGivenContentType() throws Exception {
        MockMultipartFile file = new MockMultipartFile("receipt", "photo.png", "image/png", new byte[] {1, 2, 3});

        StoredFile stored = storageService.store(file, "spends/u1/s1.jpg", "image/jpeg");

        ArgumentCaptor<ObjectMetadata> metadata = ArgumentCaptor.forClass(ObjectMetadata.class);
        verify(s3Template).upload(eq(BUCKET), eq("spends/u1/s1.jpg"), any(InputStream.class), metadata.capture());
        assertThat(metadata.getValue().getContentType()).isEqualTo("image/jpeg");
        assertThat(stored).isEqualTo(new StoredFile("spends/u1/s1.jpg", "image/jpeg", 3));
    }

    @Test
    void loadReadsTheWholeObject() throws Exception {
        S3Resource object = mock(S3Resource.class);
        when(object.getContentAsByteArray()).thenReturn(new byte[] {4, 5, 6});
        when(s3Template.download(BUCKET, "spends/u1/s1.jpg")).thenReturn(object);

        Resource loaded = storageService.load("spends/u1/s1.jpg");

        assertThat(loaded.getContentAsByteArray()).containsExactly(4, 5, 6);
    }

    @Test
    void deleteFileDeletesTheKey() {
        storageService.deleteFile("spends/u1/s1.jpg");

        verify(s3Template).deleteObject(BUCKET, "spends/u1/s1.jpg");
    }

    // listObjects returns at most one page of 1000 keys, so deleteDirectory lists again until nothing is left.
    @Test
    void deleteDirectoryListsAgainUntilThePrefixIsEmpty() {
        List<S3Resource> firstPage = List.of(object("spends/u1/a.jpg"), object("spends/u1/b.jpg"));
        List<S3Resource> secondPage = List.of(object("spends/u1/c.jpg"));
        when(s3Template.listObjects(BUCKET, "spends/u1/")).thenReturn(firstPage, secondPage, List.of());

        storageService.deleteDirectory("spends/u1");

        InOrder order = inOrder(s3Template);
        order.verify(s3Template).listObjects(BUCKET, "spends/u1/");
        order.verify(s3Template).deleteObject(BUCKET, "spends/u1/a.jpg");
        order.verify(s3Template).deleteObject(BUCKET, "spends/u1/b.jpg");
        order.verify(s3Template).listObjects(BUCKET, "spends/u1/");
        order.verify(s3Template).deleteObject(BUCKET, "spends/u1/c.jpg");
        order.verify(s3Template).listObjects(BUCKET, "spends/u1/");
        verify(s3Template, times(3)).deleteObject(eq(BUCKET), anyString());
    }

    @Test
    void deleteDirectoryWithNothingInItDeletesNothing() {
        when(s3Template.listObjects(BUCKET, "spends/u1/")).thenReturn(List.of());

        storageService.deleteDirectory("spends/u1/");

        verify(s3Template, never()).deleteObject(anyString(), anyString());
    }

    private static S3Resource object(String key) {
        S3Resource object = mock(S3Resource.class);
        when(object.getFilename()).thenReturn(key);
        return object;
    }
}
