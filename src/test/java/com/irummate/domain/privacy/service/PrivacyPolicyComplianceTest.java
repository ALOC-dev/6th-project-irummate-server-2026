package com.irummate.domain.privacy.service;

import com.irummate.domain.admin.service.AdminCertificationService;
import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.certification.service.CertificationLifecycleService;
import com.irummate.domain.privacy.entity.*;
import com.irummate.domain.privacy.repository.*;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.scheduler.IncompleteAccountCleanupScheduler;
import com.irummate.domain.user.service.UserDetailsService;
import com.irummate.global.s3.S3Utils;
import com.irummate.global.util.HashIdsUtils;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.Clock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PrivacyPolicyComplianceTest {
 @Test void purgeDeletesThenClearsAndStopsOnS3Failure() {
  var repo=mock(CertificationRepository.class); var s3=mock(S3Utils.class); var tm=mock(PlatformTransactionManager.class);
  doThrow(new RuntimeException("s3")).when(s3).delete("k"); when(tm.getTransaction(any())).thenReturn(null); var service=new CertificationLifecycleService(repo,s3,Clock.systemUTC(),tm,7);
  assertThrows(Exception.class,()->service.purgeSingleImage(1L,"k")); verify(repo,never()).clearImageKeyIfMatches(any(),any(),any());
 }
 @Test void purgeDeletesThenClearsOnSuccess() {
  var repo=mock(CertificationRepository.class); var s3=mock(S3Utils.class); var tm=mock(PlatformTransactionManager.class);
  when(tm.getTransaction(any())).thenReturn(mock(org.springframework.transaction.TransactionStatus.class)); var service=new CertificationLifecycleService(repo,s3,Clock.systemUTC(),tm,7);
  service.purgeSingleImage(1L,"k"); verify(s3).delete("k"); verify(repo).clearImageKeyIfMatches(eq(1L),eq("k"),any());
 }
 @Test void withdrawAnonymizesOauthId() { Users u=Users.builder().oauthId("original").build(); u.withdraw(); assertFalse(u.getOauthId().contains("original")); assertTrue(u.getOauthId().startsWith("withdrawn_")); }
 @Test void adminCertificationReturnsNullUrlWhenImageAlreadyPurged() throws Exception {
  var repo=mock(CertificationRepository.class); var s3=mock(S3Utils.class); var id=UUID.randomUUID(); var user=Users.builder().oauthId("x").build(); var cert=Certification.builder().user(user).semester("2026-1").imageKey(null).build();
  var field=Certification.class.getDeclaredField("publicId"); field.setAccessible(true); field.set(cert,id); when(repo.findByPublicId(id)).thenReturn(Optional.of(cert));
  var result=new AdminCertificationService(repo,mock(HashIdsUtils.class),s3,mock(UsersRepository.class)).getCertification(id);
  assertNull(result.getImageUrl()); verify(s3,never()).createDownloadUrl(anyString());
 }
 @Test void incompleteCleanupContinues() {
  var users=mock(UsersRepository.class); var svc=mock(UserDetailsService.class); var clock=Clock.systemUTC(); when(users.findIncompleteAccountIds(any(),any())).thenReturn(List.of(1L,2L)); doThrow(new RuntimeException()).when(svc).withdraw(1L);
  new IncompleteAccountCleanupScheduler(users,svc,clock).cleanupIncompleteAccounts(); verify(svc).withdraw(2L);
 }
 @Test void optionalAiConsentAndHistory() {
  var users=mock(UsersRepository.class); var consents=mock(PrivacyConsentsRepository.class); var history=mock(ConsentHistoryRepository.class); var u=Users.builder().oauthId("x").build(); u.confirmAge(true, "1.0"); when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(u)); when(consents.findById(1L)).thenReturn(Optional.empty());
  var s=new PrivacyConsentService(users,consents,history,Clock.systemUTC()); s.submitOnboarding(1L,true,"2.0",true,"2.0",(Boolean)null,null); verify(history,never()).save(argThat(h->h!=null && h.getConsentType()==ConsentType.AI_CERT_TRAINING)); s.changeHistoryConsent(1L,ConsentType.CERTIFICATION_COLLECTION,ConsentChoice.Action.AGREE,"1.0"); verify(history).save(argThat(h->h!=null && h.getConsentType()==ConsentType.CERTIFICATION_COLLECTION));
 }
}
