package com.irummate.domain.auth.service;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.util.Optional;
import com.irummate.domain.auth.entity.AppleCredential;

class AppleCredentialServiceTransactionTest {
    @Test void revokesAndDeletesPendingCredential() {
        var repo=mock(com.irummate.domain.auth.repository.AppleCredentialRepository.class); var cipher=mock(AppleTokenCipher.class); var props=mock(com.irummate.global.config.AppleProperties.class); var client=mock(AppleOAuthClient.class); var c=new AppleCredential(1L,"cid","enc"); c.requestRevocation();
        when(repo.findLocked(1L)).thenReturn(Optional.of(c)); when(cipher.decrypt("enc")).thenReturn("raw");
        new AppleCredentialService(repo,cipher,props,client).revokePending(1L); verify(client).revoke("cid","raw"); verify(repo).delete(c);
    }
    @Test void doesNotDeleteWhenRevokeFails() { var repo=mock(com.irummate.domain.auth.repository.AppleCredentialRepository.class); var cipher=mock(AppleTokenCipher.class); var props=mock(com.irummate.global.config.AppleProperties.class); var client=mock(AppleOAuthClient.class); var c=new AppleCredential(1L,"cid","enc"); c.requestRevocation(); when(repo.findLocked(1L)).thenReturn(Optional.of(c)); when(cipher.decrypt("enc")).thenReturn("raw"); doThrow(new RuntimeException()).when(client).revoke("cid","raw"); org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,()->new AppleCredentialService(repo,cipher,props,client).revokePending(1L)); verify(repo,never()).delete(c); }
    @Test
    void revokePendingStartsNewTransaction() throws Exception {
        Method method = AppleCredentialService.class.getMethod("revokePending", Long.class);
        Transactional tx = method.getAnnotation(Transactional.class);
        assertThat(tx).isNotNull();
        assertThat(tx.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }
}
